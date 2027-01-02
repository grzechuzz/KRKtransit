#!/usr/bin/env python3
import argparse
from contextlib import contextmanager
from dataclasses import dataclass
import fcntl
import getpass
import hashlib
import json
import os
import pwd
from pathlib import Path
import shlex
import shutil
import signal
import subprocess
import sys
import tempfile
import time
from urllib.parse import quote
from urllib.request import Request, urlopen
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parent))
from release import SERVICES, TAG_PATTERN, DIGEST_PATTERN, RUNTIME_FILES, checked, runtime_fingerprint


INFRASTRUCTURE = ('postgres', 'redis')
ORDER = ('schedule', 'stop-events', 'live-vehicles', 'prediction', 'journey-planner', 'public-api', 'ingestion')
MIGRATORS = {'schedule': 'schedule-migrate', 'stop-events': 'stop-events-migrate'}
MAX_MANIFEST_BYTES = 16384
HISTORY_SQL = """
SELECT json_build_object(
 'schedule', (SELECT coalesce(json_agg(row_to_json(h) ORDER BY installed_rank), '[]'::json)
              FROM (SELECT installed_rank, version, checksum, success FROM gtfs_schedule.flyway_schema_history) h),
 'stop-events', (SELECT coalesce(json_agg(row_to_json(h) ORDER BY installed_rank), '[]'::json)
                 FROM (SELECT installed_rank, version, checksum, success FROM stop_events.flyway_schema_history) h)
);
"""


def parse_manifest(data, repository, expected_tag, namespace=None):
    if not isinstance(data, bytes) or len(data) > MAX_MANIFEST_BYTES:
        raise ValueError('Release manifest is too large or not bytes.')
    checked(repository, r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', 'repository')
    checked(expected_tag, TAG_PATTERN, 'release tag')
    values = {}
    for line in data.decode('ascii').splitlines():
        if not line or '=' not in line:
            raise ValueError('Release manifest must contain simple KEY=value lines.')
        name, value = line.split('=', 1)
        if name in values:
            raise ValueError('Duplicate release manifest field.')
        values[name] = value
    required = {'RELEASE_FORMAT', 'RELEASE_VERSION', 'RELEASE_COMMIT', 'RELEASE_RUNTIME_SHA256',
                *(key for _, key in SERVICES.values())}
    if values.keys() != required or values['RELEASE_FORMAT'] != '2' or values['RELEASE_VERSION'] != expected_tag:
        raise ValueError('Release manifest format, fields or version do not match.')
    checked(values['RELEASE_COMMIT'], r'[a-f0-9]{40}', 'release commit')
    checked(values['RELEASE_RUNTIME_SHA256'], r'[a-f0-9]{64}', 'runtime configuration fingerprint')
    namespace = namespace or f'ghcr.io/{repository.lower()}'
    images = {}
    for service, (module, key) in SERVICES.items():
        prefix = namespace + '/' + module + '@'
        value = values[key]
        if not value.startswith(prefix):
            raise ValueError(f'Unexpected image namespace for {service}.')
        checked(value.removeprefix(prefix), DIGEST_PATTERN, 'release image digest')
        images[service] = value
    return {'version': expected_tag, 'commit': values['RELEASE_COMMIT'],
            'runtime_sha256': values['RELEASE_RUNTIME_SHA256'], 'images': images}


def manifest_bytes(release):
    lines = ['RELEASE_FORMAT=2', f'RELEASE_VERSION={release["version"]}', f'RELEASE_COMMIT={release["commit"]}',
             f'RELEASE_RUNTIME_SHA256={release["runtime_sha256"]}']
    lines.extend(f'{key}={release["images"][service]}' for service, (_, key) in SERVICES.items())
    return ('\n'.join(lines) + '\n').encode('ascii')


def public_request(url, limit):
    request = Request(url, headers={'User-Agent': 'krktransit-deploy', 'Accept': 'application/vnd.github+json'})
    with urlopen(request, timeout=30) as response:
        if not response.url.startswith('https://'):
            raise ValueError('Release download redirected away from HTTPS.')
        data = response.read(limit + 1)
    if len(data) > limit:
        raise ValueError('GitHub response exceeds the expected size.')
    return data


def fetch_release(repository, tag):
    checked(repository, r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', 'repository')
    checked(tag, TAG_PATTERN, 'release tag')
    api = f'https://api.github.com/repos/{repository}/'
    metadata = json.loads(public_request(api + 'releases/tags/' + quote(tag, safe=''), 1048576))
    if metadata.get('draft') or metadata.get('tag_name') != tag or not metadata.get('published_at'):
        raise ValueError('Only a matching published GitHub release can be deployed.')
    assets = [asset for asset in metadata.get('assets', []) if asset['name'] == 'release.env']
    if len(assets) != 1:
        raise ValueError('The release needs exactly one release.env asset.')
    digest = checked(assets[0].get('digest') or '', DIGEST_PATTERN, 'release asset digest')
    data = public_request(f'https://github.com/{repository}/releases/download/{quote(tag, safe="")}/release.env', MAX_MANIFEST_BYTES)
    if 'sha256:' + hashlib.sha256(data).hexdigest() != digest:
        raise ValueError('The release asset does not match GitHub metadata.')
    release = parse_manifest(data, repository, tag)
    reference = json.loads(public_request(api + 'git/ref/tags/' + quote(tag, safe=''), 65536))['object']
    for _ in range(5):
        if reference['type'] == 'commit':
            break
        if reference['type'] != 'tag':
            raise ValueError('Release tag does not identify a commit.')
        checked(reference['sha'], r'[a-f0-9]{40}', 'tag object')
        reference = json.loads(public_request(api + 'git/tags/' + reference['sha'], 65536))['object']
    if reference['type'] != 'commit' or reference['sha'] != release['commit']:
        raise ValueError('Release tag and manifest identify different commits.')
    comparison = json.loads(public_request(api + f'compare/{release["commit"]}...main', 4194304))
    if comparison.get('status') not in {'ahead', 'identical'}:
        raise ValueError('Release commit is not part of main.')
    return release


@dataclass(frozen=True)
class Config:
    directory: Path
    state: Path
    project: str
    repository: str
    override: Path
    backup_script: Path
    docker_config: Path
    minimum_free_gib: float = 8
    wait_seconds: int = 300
    stability_seconds: int = 10


class CommandFailure(RuntimeError):
    pass


class Commands:
    def __init__(self, config):
        self.config = config
        self.environment = {name: value for name, value in os.environ.items()
                            if not name.startswith(('DOCKER_', 'COMPOSE_'))
                            and name not in {key for _, key in SERVICES.values()}}
        self.environment.update(PATH='/usr/sbin:/usr/bin:/sbin:/bin',
                                DOCKER_HOST='unix:///var/run/docker.sock',
                                DOCKER_CONFIG=str(config.docker_config))

    def execute(self, arguments, timeout=180, description='Deployment command'):
        with subprocess.Popen(arguments, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                              env=self.environment, start_new_session=True) as process:
            try:
                stdout, _ = process.communicate(timeout=timeout)
            except subprocess.TimeoutExpired as error:
                os.killpg(process.pid, signal.SIGKILL)
                process.communicate()
                raise CommandFailure(f'{description} timed out.') from error
            if process.returncode:
                raise CommandFailure(f'{description} failed with exit status {process.returncode}; raw command output is withheld to protect runtime secrets.')
            return stdout

    def docker(self, *arguments, timeout=180):
        return self.execute(['/usr/bin/docker', '--host', 'unix:///var/run/docker.sock',
                             '--config', str(self.config.docker_config), *arguments], timeout,
                            'Docker ' + arguments[0])

    def compose(self, environment, *arguments, timeout=180):
        config = self.config
        command = ['compose', '--project-directory', str(config.directory), '--project-name', config.project,
                   '--env-file', str(config.directory / '.env'), '--env-file', str(environment)]
        for path in (config.directory / 'compose.yaml', config.directory / 'compose.backup.yaml', config.override):
            command.extend(['--file', str(path)])
        return self.docker(*command, *arguments, timeout=timeout)


def atomic_write(path, data, mode=0o600):
    path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    descriptor, name = tempfile.mkstemp(dir=path.parent, prefix='.' + path.name)
    temporary = Path(name)
    try:
        with os.fdopen(descriptor, 'wb') as stream:
            os.fchmod(stream.fileno(), mode)
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


def write_json(path, value):
    atomic_write(path, (json.dumps(value, indent=2, sort_keys=True) + '\n').encode())


@contextmanager
def deployment_lock(directory):
    directory.mkdir(parents=True, exist_ok=True, mode=0o700)
    with (directory / 'operation.lock').open('a') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError as error:
            raise RuntimeError('Another deployment is already running.') from error
        yield


def remote_command(operation, tag=''):
    if operation not in {'plan', 'deploy', 'rollback', 'status'}:
        raise ValueError('Unsupported deployment operation.')
    if operation in {'plan', 'deploy'}:
        checked(tag, TAG_PATTERN, 'release tag')
        return f'{operation} {tag}'
    if tag:
        raise ValueError('Rollback/status do not accept a release tag.')
    return operation


def ssh_client(operation, tag, environment):
    command = remote_command(operation, tag)
    host = checked(environment['DEPLOY_HOST'], r'[A-Za-z0-9][A-Za-z0-9.-]*', 'deployment host')
    user = checked(environment.get('DEPLOY_USER') or 'krktransit-deploy', r'[a-z_][a-z0-9_-]*', 'deployment user')
    port = int(environment.get('DEPLOY_PORT') or '22')
    if not 1 <= port <= 65535:
        raise ValueError('Invalid SSH port.')
    host_key = environment['DEPLOY_HOST_KEY'].strip()
    checked(host_key, r'ssh-ed25519 [A-Za-z0-9+/]+={0,2}', 'verified SSH host key')
    private_key = environment['DEPLOY_SSH_KEY'].replace('\r\n', '\n')
    if not private_key.startswith('-----BEGIN OPENSSH PRIVATE KEY-----\n'):
        raise ValueError('Provide the dedicated OpenSSH private key as DEPLOY_SSH_KEY.')
    with tempfile.TemporaryDirectory(prefix='krk-deploy-') as name:
        directory = Path(name)
        key, known_hosts = directory / 'identity', directory / 'known_hosts'
        atomic_write(key, (private_key.rstrip() + '\n').encode())
        atomic_write(known_hosts, ('krktransit-production ' + host_key + '\n').encode())
        arguments = ['ssh', '-F', '/dev/null', '-T', '-p', str(port), '-i', str(key),
                     '-o', 'BatchMode=yes', '-o', 'IdentitiesOnly=yes',
                     '-o', 'StrictHostKeyChecking=yes', '-o', 'HostKeyAlias=krktransit-production',
                     '-o', f'UserKnownHostsFile={known_hosts}', '-o', 'GlobalKnownHostsFile=/dev/null',
                     '-o', 'ClearAllForwardings=yes', '-o', 'ConnectTimeout=15',
                     '-o', 'ServerAliveInterval=15', '-o', 'ServerAliveCountMax=3',
                     f'{user}@{host}', command]
        subprocess.run(arguments, stdin=subprocess.DEVNULL, check=True, timeout=2100)


def log(message):
    print(message, flush=True)


def runtime_signature(config):
    paths = ('.env', *RUNTIME_FILES)
    digest = hashlib.sha256()
    for name in paths:
        data = (config.directory / name).read_bytes()
        if name == '.env':
            data = b'\n'.join(line for line in data.splitlines() if not line.startswith(b'COMPOSE_FILE='))
        digest.update(name.encode() + b'\0' + data + b'\0')
    return digest.hexdigest()


def prepare_state(config):
    for path in (config.state, config.state / 'releases'):
        path.mkdir(parents=True, mode=0o750, exist_ok=True)
        os.chown(path, -1, config.directory.stat().st_gid)
        path.chmod(0o750)


def atomic_link(path, target):
    temporary = path.with_name('.' + path.name + '-' + uuid.uuid4().hex)
    try:
        temporary.symlink_to(target)
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


class Deployment:
    def __init__(self, config, commands=None):
        self.config = config
        self.commands = commands or Commands(config)

    def snapshot(self):
        config = self.config
        identifiers = self.commands.docker('ps', '--all', '--quiet', '--filter',
                                           'label=com.docker.compose.project=' + config.project).split()
        if not identifiers:
            raise RuntimeError('The production project is not running.')
        result = {}
        for container in json.loads(self.commands.docker('inspect', *identifiers)):
            labels = container['Config'].get('Labels') or {}
            service = labels.get('com.docker.compose.service')
            if service not in (*SERVICES, *INFRASTRUCTURE) or labels.get('com.docker.compose.oneoff', '').lower() == 'true':
                continue
            if service in result or Path(labels.get('com.docker.compose.project.working_dir', '/')).resolve() != config.directory:
                raise RuntimeError('Container ownership or service uniqueness does not match the configured checkout.')
            state = container['State']
            result[service] = dict(id=container['Id'], image=container['Image'],
                                   hash=labels.get('com.docker.compose.config-hash'),
                                   started=state['StartedAt'], running=state['Running'],
                                   health=state.get('Health', {}).get('Status'),
                                   restarts=container['RestartCount'], ports=container['NetworkSettings']['Ports'])
        if set(result) != set(SERVICES) | set(INFRASTRUCTURE):
            raise RuntimeError('Expected all seven applications, PostgreSQL and Redis in the configured project.')
        return result

    def healthy(self, snapshot, services=None):
        if any(not snapshot[name]['running'] or snapshot[name]['health'] not in {None, 'healthy'}
               for name in (snapshot if services is None else services)):
            raise RuntimeError('A production container is stopped or unhealthy.')

    def history(self, environment):
        value = self.commands.compose(environment, 'exec', '--no-TTY', '--user', 'postgres', 'postgres',
                                      'psql', '-X', '-U', 'krktransit_admin', '-d', 'krktransit',
                                      '-v', 'ON_ERROR_STOP=1', '-At', '-c', HISTORY_SQL)
        history = json.loads(value)
        if set(history) != set(MIGRATORS) or any(not row['success'] for rows in history.values() for row in rows):
            raise RuntimeError('Flyway history is incomplete or contains a failed migration.')
        return history

    def bundle(self, record):
        root = self.config.state
        directory = root / 'releases' / uuid.uuid4().hex
        directory.mkdir(parents=True, mode=0o750)
        os.chown(directory, -1, root.stat().st_gid)
        directory.chmod(0o750)
        write_json(directory / 'record.json', record)
        atomic_write(directory / 'release.env', manifest_bytes(record['release']))
        override = self.config.override.read_text()
        for service, (_, key) in SERVICES.items():
            override = override.replace('${' + key + ':?release.env required}', record['release']['images'][service])
        if '${' in override:
            raise ValueError('Unresolved deployment override variable.')
        atomic_write(directory / 'compose.release.yaml', override.encode())
        for path in directory.iterdir():
            os.chown(path, -1, root.stat().st_gid)
            path.chmod(0o640)
        return directory

    def current(self):
        return json.loads((self.config.state / 'current' / 'record.json').read_text())

    def commit(self, bundle):
        root = self.config.state
        if (root / 'current').is_symlink():
            atomic_link(root / 'previous', os.readlink(root / 'current'))
        atomic_link(root / 'current', str(bundle.relative_to(root)))
        (root / 'pending.json').unlink(missing_ok=True)

    def disk_guard(self):
        config = self.config
        docker_root = self.commands.docker('info', '--format', '{{.DockerRootDir}}').strip()
        for path in {config.directory, Path(docker_root)}:
            if shutil.disk_usage(path).free < config.minimum_free_gib * 1024 ** 3:
                raise RuntimeError('Insufficient free disk space for a deployment; no images were pruned.')

    def preflight(self, record, snapshot, operation):
        self.healthy(snapshot, INFRASTRUCTURE)
        if record['signature'] != runtime_signature(self.config):
            raise RuntimeError('Compose configuration or runtime environment changed; review and bootstrap locally before deploying images.')
        for service in SERVICES:
            image = json.loads(self.commands.docker('image', 'inspect', record['release']['images'][service]))[0]['Id']
            if image != snapshot[service]['image']:
                raise RuntimeError('Running application images differ from the active release; review locally.')
        if operation == 'rollback':
            return
        self.disk_guard()
        self.commands.execute(['/usr/bin/python3', '-I', str(self.config.backup_script), 'check',
                               '--directory', str(self.config.directory), '--project', self.config.project],
                              timeout=180, description='Backup preflight')

    def configuration(self, environment, snapshot):
        hashes = dict(line.split() for line in self.commands.compose(environment, 'config', '--hash', '*').splitlines())
        for service in INFRASTRUCTURE:
            if hashes[service] != snapshot[service]['hash']:
                raise RuntimeError(f'{service} configuration differs from its running container; deployment refused.')
        return hashes

    def changes(self, release, hashes, snapshot):
        changed = []
        for service in ORDER:
            image = json.loads(self.commands.docker('image', 'inspect', release['images'][service]))[0]['Id']
            if (snapshot[service]['image'] != image or snapshot[service]['hash'] != hashes[service]
                    or not snapshot[service]['running'] or snapshot[service]['health'] not in {None, 'healthy'}):
                changed.append(service)
        return changed

    def assert_preserved(self, before, changed):
        after = self.snapshot()
        for service in (*INFRASTRUCTURE, *(item for item in SERVICES if item not in changed)):
            if (before[service]['id'], before[service]['started']) != (after[service]['id'], after[service]['started']):
                raise RuntimeError(f'{service} unexpectedly changed during deployment.')
        return after

    def probe(self, snapshot):
        self.healthy(snapshot)
        ports = snapshot['public-api']['ports'].get('8000/tcp') or []
        if len(ports) != 1 or ports[0]['HostIp'] != '127.0.0.1':
            raise RuntimeError('Expected one loopback-only Public API binding.')
        base = 'http://127.0.0.1:' + str(int(ports[0]['HostPort']))
        for path in ('/health', '/v1/vehicles/positions'):
            with urlopen(base + path, timeout=15) as response:
                data = response.read(4194305)
                if response.status != 200 or len(data) > 4194304:
                    raise RuntimeError('Public API smoke check failed.')
                value = json.loads(data)
                if path == '/health' and value.get('status') != 'healthy':
                    raise RuntimeError('Public API health check failed.')
                if path != '/health' and (not isinstance(value.get('vehicles'), list) or value.get('count') != len(value['vehicles'])):
                    raise RuntimeError('Public API positions check failed.')

    def check_result(self, before, changed):
        first = self.assert_preserved(before, changed)
        self.healthy(first)
        time.sleep(self.config.stability_seconds)
        second = self.assert_preserved(before, changed)
        self.healthy(second)
        for service in SERVICES:
            if (first[service]['id'], first[service]['started'], first[service]['restarts']) != (
                    second[service]['id'], second[service]['started'], second[service]['restarts']):
                raise RuntimeError(f'{service} restarted during the stability check.')
        self.probe(second)

    def one_shot(self, environment, service):
        name = self.config.project + '-deploy-' + uuid.uuid4().hex
        try:
            self.commands.compose(environment, 'run', '--name', name, '--no-deps', '--no-TTY',
                                  '--pull', 'never', service, timeout=self.config.wait_seconds)
        finally:
            if self.commands.docker('ps', '--all', '--quiet', '--filter', 'name=^/' + name + '$').strip():
                self.commands.docker('rm', '--force', '--volumes', name)

    def update(self, environment, changed):
        for service in changed:
            self.commands.compose(environment, 'up', '--detach', '--no-deps', '--no-build', '--pull', 'never',
                                  '--force-recreate', '--wait', '--wait-timeout', str(self.config.wait_seconds), service,
                                  timeout=self.config.wait_seconds + 60)

    def bootstrap(self):
        config = self.config
        prepare_state(config)
        if (config.state / 'pending.json').exists():
            raise RuntimeError('An interrupted deployment needs local recovery before bootstrap.')
        before = self.snapshot()
        self.healthy(before)
        self.disk_guard()
        suffix = uuid.uuid4().hex
        images = {}
        for service, (module, _) in SERVICES.items():
            images[service] = f'krktransit/rollback/{module}:{suffix}'
            self.commands.docker('image', 'tag', before[service]['image'], images[service])
        release = dict(version='bootstrap-' + suffix, commit='0' * 40,
                       runtime_sha256=runtime_fingerprint(config.directory), images=images)
        record = dict(release=release, signature=runtime_signature(config))
        bundle = self.bundle(record)
        environment = bundle / 'release.env'
        self.configuration(environment, before)
        record['history'] = self.history(environment)
        write_json(bundle / 'record.json', record)
        self.commit(bundle)
        for name in ('release.env', 'compose.release.yaml'):
            atomic_link(config.directory / name, str(config.state / 'current' / name))
        path = config.directory / '.env'
        original = path.stat()
        lines = [line for line in path.read_bytes().splitlines() if not line.startswith(b'COMPOSE_FILE=')]
        lines.append(b'COMPOSE_FILE=compose.yaml:compose.backup.yaml:compose.release.yaml')
        atomic_write(path, b'\n'.join(lines) + b'\n', original.st_mode & 0o777)
        os.chown(path, original.st_uid, original.st_gid)
        self.assert_preserved(before, [])
        log('Bootstrap saved the actual running image IDs; no containers were restarted.')

    def run(self, operation, tag=''):
        config = self.config
        with deployment_lock(config.state):
            record = self.current()
            if operation == 'status':
                snapshot = self.snapshot()
                log(json.dumps(dict(version=record['release']['version'],
                                    pending=(config.state / 'pending.json').exists(),
                                    services={name: dict(running=item['running'], health=item['health'],
                                                         restarts=item['restarts']) for name, item in snapshot.items()})))
                return
            if (config.state / 'pending.json').exists():
                raise RuntimeError('A previous deployment is incomplete; local operator review is required.')
            before = self.snapshot()
            self.preflight(record, before, operation)
            if self.history(config.state / 'current' / 'release.env') != record['history']:
                raise RuntimeError('Database schema differs from the active release record; review locally.')
            if operation == 'rollback':
                target = json.loads((config.state / 'previous' / 'record.json').read_text())
                if target['signature'] != record['signature'] or target['history'] != record['history']:
                    raise RuntimeError('Rollback would cross a configuration or schema change; review locally.')
                release = target['release']
            else:
                release = fetch_release(config.repository, tag)
            if release['runtime_sha256'] != runtime_fingerprint(config.directory):
                raise RuntimeError('Release runtime configuration differs from the server; update the reviewed runtime files and bootstrap locally before deploying images.')
            candidate = self.bundle(dict(release=release, signature=record['signature'], history=record['history']))
            environment = candidate / 'release.env'
            hashes = self.configuration(environment, before)
            if operation == 'plan':
                changed = [name for name in ORDER if release['images'][name] != record['release']['images'][name]
                           or hashes[name] != before[name]['hash'] or not before[name]['running']
                           or before[name]['health'] not in {None, 'healthy'}]
                log(json.dumps(dict(version=release['version'], application_updates=changed,
                                    migration_checks=[name for name in changed if name in MIGRATORS],
                                    infrastructure_restarts=[])))
                return
            if operation != 'rollback':
                for service in ORDER:
                    log('Pulling verified image for ' + service + '.')
                    self.commands.docker('image', 'pull', release['images'][service], timeout=300)
                    self.disk_guard()
            changed = self.changes(release, hashes, before)
            write_json(config.state / 'pending.json', dict(candidate=str(candidate), previous=os.readlink(config.state / 'current')))
            migration_services = [name for name in changed if name in MIGRATORS and before[name]['image'] !=
                                  json.loads(self.commands.docker('image', 'inspect', release['images'][name]))[0]['Id']]
            applications_started = False
            try:
                if operation != 'rollback':
                    for service in migration_services:
                        log('Checking pending migrations for ' + service + '.')
                        self.one_shot(environment, MIGRATORS[service])
                    if migration_services:
                        self.one_shot(environment, 'database-grants')
                history = self.history(environment)
                applications_started = True
                log('Updating applications: ' + (', '.join(changed) or 'none') + '.')
                self.update(environment, changed)
                self.check_result(before, changed)
                write_json(candidate / 'record.json', dict(release=release, signature=record['signature'], history=history))
            except Exception as error:
                log('Deployment step failed: ' + (str(error) if isinstance(error, RuntimeError) else type(error).__name__))
                try:
                    if self.history(environment) != record['history']:
                        log('Schema changed; automatic image downgrade is disabled. Local review is required; pending state retained.')
                    else:
                        if applications_started:
                            log('Application checks failed; restoring previous application images.')
                            self.update(config.state / 'current' / 'release.env', changed)
                            self.check_result(before, changed)
                        self.assert_preserved(before, changed if applications_started else [])
                        (config.state / 'pending.json').unlink()
                except Exception:
                    log('Recovery could not be verified; pending state retained for local review.')
                raise RuntimeError('Deployment failed; inspect the protected deployment journal and pending state.') from error
            self.commit(candidate)
            self.assert_preserved(before, changed)
            log('Release ' + release['version'] + ' is active; PostgreSQL and Redis were preserved.')


INSTALL_DIRECTORY = Path('/opt/krktransit-deploy')
CONFIG_PATH = Path('/etc/krktransit-deploy/config.json')
DEPLOY_USER = 'krktransit-deploy'


def load_config():
    value = json.loads(CONFIG_PATH.read_text())
    for key in ('directory', 'state', 'override', 'backup_script', 'docker_config'):
        value[key] = Path(value[key])
    return Config(**value)


def require_root():
    if os.geteuid() != 0:
        raise RuntimeError('This operation requires local root access.')
    os.umask(0o077)


def dispatch_ssh():
    require_root()
    supplied = shlex.split(os.environ.get('SSH_ORIGINAL_COMMAND', ''))
    if not supplied or len(supplied) > 2:
        raise ValueError('Expected plan/deploy TAG, rollback or status.')
    command = remote_command(supplied[0], supplied[1] if len(supplied) == 2 else '')
    unit = 'krktransit-deploy-' + uuid.uuid4().hex
    result = subprocess.run(['/usr/bin/systemd-run', '--quiet', '--wait', '--collect', '--unit', unit,
                             '--property=UMask=0077', '--property=RuntimeMaxSec=1800',
                             '/usr/bin/python3', '-I', str(INSTALL_DIRECTORY / 'deploy.py'),
                             'worker', *command.split()], stdin=subprocess.DEVNULL, check=False)
    subprocess.run(['/usr/bin/journalctl', '--unit', unit, '--no-pager', '--output', 'cat', '--lines', '100'],
                   stdin=subprocess.DEVNULL, check=False)
    if result.returncode:
        raise RuntimeError('The deployment worker failed; status remains available through the restricted SSH command.')


def install(args):
    require_root()
    if CONFIG_PATH.exists():
        raise RuntimeError('Deployment is already installed; review installed code/configuration locally before updating it.')
    try:
        pwd.getpwnam(DEPLOY_USER)
    except KeyError:
        pass
    else:
        raise RuntimeError('The deployment account already exists; review it locally before installing.')
    directory = args.directory.resolve(strict=True)
    checked(args.project, r'[a-z0-9][a-z0-9_-]*', 'Compose project')
    checked(args.repository, r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', 'repository')
    checked(args.registry_user, r'[A-Za-z0-9][A-Za-z0-9-]*', 'registry username')
    public_key = args.public_key.read_text().strip()
    parts = public_key.split()
    if len(parts) < 2:
        raise ValueError('Provide the dedicated deployment SSH public key.')
    public_key = ' '.join(parts[:2])
    checked(public_key, r'ssh-ed25519 [A-Za-z0-9+/]+={0,2}', 'deployment public key')
    if not (directory / '.env').is_file() or not (directory / 'compose.backup.yaml').is_file():
        raise ValueError('Expected an existing production checkout with backups configured.')
    for name in ('release.env', 'compose.release.yaml'):
        if (directory / name).exists() or (directory / name).is_symlink():
            raise ValueError('Existing release files need local review before installation.')
    for path in (INSTALL_DIRECTORY, CONFIG_PATH.parent):
        path.mkdir(mode=0o700, parents=True, exist_ok=True)
        os.chown(path, 0, 0)
        path.chmod(0o700)
    source = Path(__file__).resolve().parent
    for name in ('deploy.py', 'release.py', 'backup.py'):
        atomic_write(INSTALL_DIRECTORY / name, (source / name).read_bytes())
    atomic_write(INSTALL_DIRECTORY / 'compose.deploy.yaml', (source.parent / 'compose.deploy.yaml').read_bytes())
    docker_config = CONFIG_PATH.parent / 'docker'
    docker_config.mkdir(mode=0o700, exist_ok=True)
    config = Config(directory=directory, state=Path('/var/lib/krktransit-deploy'), project=args.project,
                    repository=args.repository, override=INSTALL_DIRECTORY / 'compose.deploy.yaml',
                    backup_script=INSTALL_DIRECTORY / 'backup.py', docker_config=docker_config)
    prepare_state(config)
    token = getpass.getpass('Dedicated GHCR read:packages token (stored only on this VPS): ')
    if not token or '\n' in token:
        raise ValueError('Expected a nonempty GHCR token.')
    result = subprocess.run(['/usr/bin/docker', '--host', 'unix:///var/run/docker.sock', '--config', str(docker_config),
                             'login', 'ghcr.io', '--username', args.registry_user, '--password-stdin'],
                            input=token + '\n', text=True, capture_output=True, timeout=60, check=False)
    del token
    if result.returncode:
        raise RuntimeError('GHCR login failed; deployment access was not enabled.')
    deployment = Deployment(config)
    with deployment_lock(config.state):
        deployment.bootstrap()
    value = {key: str(item) if isinstance(item, Path) else item for key, item in vars(config).items()}
    write_json(CONFIG_PATH, value)
    try:
        pwd.getpwnam(DEPLOY_USER)
    except KeyError:
        subprocess.run(['/usr/sbin/useradd', '--home-dir', '/var/lib/krktransit-deploy-ssh',
                        '--shell', '/bin/sh', '--no-create-home', DEPLOY_USER], check=True)
    account = pwd.getpwnam(DEPLOY_USER)
    if account.pw_dir != '/var/lib/krktransit-deploy-ssh' or account.pw_uid == 0:
        raise RuntimeError('Existing deployment account does not match the restricted account definition.')
    subprocess.run(['/usr/bin/passwd', '--lock', DEPLOY_USER], capture_output=True, check=True)
    for path in (Path(account.pw_dir), Path(account.pw_dir) / '.ssh'):
        path.mkdir(mode=0o755, parents=True, exist_ok=True)
        os.chown(path, 0, 0)
        path.chmod(0o755)
    forced = '/usr/bin/sudo -n /usr/bin/python3 -I /opt/krktransit-deploy/deploy.py ssh'
    atomic_write(Path(account.pw_dir) / '.ssh' / 'authorized_keys',
                 (f'restrict,command="{forced}" {public_key}\n').encode(), 0o644)
    sudoers = (f'Defaults:{DEPLOY_USER} env_keep += "SSH_ORIGINAL_COMMAND"\n'
               f'{DEPLOY_USER} ALL=(root) NOPASSWD: /usr/bin/python3 -I /opt/krktransit-deploy/deploy.py ssh\n')
    sudo_path = Path('/etc/sudoers.d/krktransit-deploy')
    with tempfile.NamedTemporaryFile(mode='w', prefix='krk-sudoers-') as stream:
        stream.write(sudoers)
        stream.flush()
        subprocess.run(['/usr/sbin/visudo', '--check', '--file', stream.name], capture_output=True, check=True)
    atomic_write(sudo_path, sudoers.encode(), 0o440)
    log('Restricted deployment access installed. No containers were restarted. GitHub production secrets must be configured separately.')


def main():
    parser = argparse.ArgumentParser(description='Deploy published application images without recreating PostgreSQL or Redis.')
    modes = parser.add_subparsers(dest='mode', required=True)
    for name in ('client', 'worker'):
        sub = modes.add_parser(name)
        sub.add_argument('operation', choices=('plan', 'deploy', 'rollback', 'status'))
        sub.add_argument('tag', nargs='?', default='')
    modes.add_parser('ssh')
    setup = modes.add_parser('install')
    setup.add_argument('--directory', type=Path, required=True)
    setup.add_argument('--project', default='krktransit')
    setup.add_argument('--repository', required=True)
    setup.add_argument('--public-key', type=Path, required=True)
    setup.add_argument('--registry-user', required=True)
    bootstrap = modes.add_parser('bootstrap')
    bootstrap.add_argument('--acknowledge-incomplete', action='store_true')
    args = parser.parse_args()
    if args.mode == 'client':
        ssh_client(args.operation, args.tag, os.environ)
    elif args.mode == 'install':
        install(args)
    elif args.mode == 'ssh':
        dispatch_ssh()
    else:
        require_root()
        config = load_config()
        deployment = Deployment(config)
        if args.mode == 'bootstrap':
            with deployment_lock(config.state):
                pending = config.state / 'pending.json'
                if args.acknowledge_incomplete and pending.exists():
                    os.replace(pending, config.state / ('reviewed-' + uuid.uuid4().hex + '.json'))
                deployment.bootstrap()
        else:
            remote_command(args.operation, args.tag)
            deployment.run(args.operation, args.tag)


if __name__ == '__main__':
    try:
        main()
    except (RuntimeError, ValueError) as error:
        log('Deployment command failed: ' + str(error))
        sys.exit(1)
    except Exception:
        log('Deployment command failed. Runtime secrets and raw subprocess output are withheld; use status and local operator review.')
        sys.exit(1)
