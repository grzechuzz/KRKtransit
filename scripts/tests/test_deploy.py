import copy
import hashlib
import json
import os
import re
import shutil
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch


SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
import deploy


REPOSITORY = 'example/transit'
TAG = 'v0.1.0-rc.1'


OVERLAY = SCRIPTS.parent / 'compose.deploy.yaml'
APPLICATION_CONTAINERS = (*deploy.ORDER, *deploy.MIGRATORS.values())
MODULE_SERVICES = {migrator: service for service, migrator in deploy.MIGRATORS.items()}


def overlay_services(text):
    services, current = {}, None
    for line in text.split('services:\n', 1)[1].splitlines():
        if line.startswith('  ') and not line.startswith('   ') and line.endswith(':'):
            current = line.strip()[:-1]
            services[current] = []
        elif current:
            services[current].append(line.strip())
    return services


def compose_variables():
    text = ''.join((SCRIPTS.parent / name).read_text() for name in ('compose.yaml', 'compose.backup.yaml', 'compose.deploy.yaml'))
    return sorted(set(re.findall(r'\$\{([A-Z][A-Z0-9_]*)', text)))


def dummy_value(name):
    if name.endswith('_PORT'):
        return '18001'
    if name.endswith('_IMAGE'):
        return 'example/transit:test'
    return 'fixture'


def resolved_compose(directory, *files, extra=(), settings=()):
    environment = directory / 'fixture.env'
    environment.write_text(''.join(f'{name}={dummy_value(name)}\n' for name in compose_variables())
                           + ''.join(f'{line}\n' for line in settings))
    arguments = ['docker', 'compose', '--project-name', 'krktransit', '--project-directory', str(SCRIPTS.parent), '--env-file', str(environment)]
    for name in files:
        arguments += ['-f', str(SCRIPTS.parent / name)]
    result = subprocess.run([*arguments, 'config', *extra], capture_output=True, text=True, check=True)
    return result.stdout


def compose_hashes(directory, *files):
    lines = resolved_compose(directory, *files, extra=('--hash', '*')).split()
    return dict(zip(lines[::2], lines[1::2]))


def docker_compose_available():
    if shutil.which('docker') is None:
        return False
    return subprocess.run(['docker', 'compose', 'version'], capture_output=True).returncode == 0


def release(tag=TAG, number='a'):
    return dict(version=tag, commit='a' * 40, runtime_sha256='c' * 64,
                images={service: f'ghcr.io/{REPOSITORY}/{module}@sha256:{number * 64}'
                        for service, (module, _) in deploy.SERVICES.items()})


def snapshot():
    return {name: dict(id=name + '-container', image=name + '-image', hash=name + '-hash',
                       started='before', running=True, health=None if name == 'ingestion' else 'healthy',
                       restarts=0, ports={}) for name in (*deploy.SERVICES, *deploy.INFRASTRUCTURE)}


class ManifestTests(unittest.TestCase):
    def test_round_trip(self):
        expected = release()
        self.assertEqual(expected, deploy.parse_manifest(deploy.manifest_bytes(expected), REPOSITORY, TAG))

    def test_rejects_missing_extra_duplicate_and_shell_fields(self):
        valid = deploy.manifest_bytes(release())
        variants = [valid.split(b'\n', 1)[1], valid + b'EXTRA=yes\n', valid + b'RELEASE_FORMAT=2\n',
                    valid.replace(b'RELEASE_FORMAT=2', b'RELEASE_FORMAT=$(id)'), valid + b'\n',
                    valid.replace(b'RELEASE_COMMIT=' + b'a' * 40, b'RELEASE_COMMIT=main')]
        for value in variants:
            with self.subTest(value=value[:40]), self.assertRaises((ValueError, UnicodeError)):
                deploy.parse_manifest(value, REPOSITORY, TAG)

    def test_requires_format_two_and_a_valid_runtime_fingerprint(self):
        valid = deploy.manifest_bytes(release())
        for data in (valid.replace(b'RELEASE_FORMAT=2', b'RELEASE_FORMAT=1'),
                     valid.replace(b'RELEASE_RUNTIME_SHA256=' + b'c' * 64 + b'\n', b''),
                     valid.replace(b'RELEASE_RUNTIME_SHA256=' + b'c' * 64, b'RELEASE_RUNTIME_SHA256=invalid')):
            with self.subTest(data=data[:30]), self.assertRaises(ValueError):
                deploy.parse_manifest(data, REPOSITORY, TAG)

    def test_requires_exact_tag_and_all_expected_digest_namespaces(self):
        for value in ('ghcr.io/attacker/image@sha256:' + 'b' * 64,
                      'ghcr.io/example/transit/prediction-service:latest',
                      'ghcr.io/example/transit/prediction-service@sha256:' + 'z' * 64):
            data = release()
            data['images']['prediction'] = value
            with self.assertRaises(ValueError):
                deploy.parse_manifest(deploy.manifest_bytes(data), REPOSITORY, TAG)
        with self.assertRaises(ValueError):
            deploy.parse_manifest(deploy.manifest_bytes(release()), REPOSITORY, 'v1.0.0')

    def test_size_ascii_and_nonbytes(self):
        for data in (b'a' * 16385, b'\xff', 'not bytes'):
            with self.assertRaises(ValueError):
                deploy.parse_manifest(data, REPOSITORY, TAG)

    def github(self, mutate=None):
        manifest = deploy.manifest_bytes(release())
        metadata = dict(tag_name=TAG, draft=False, published_at='date',
                        assets=[dict(name='release.env', digest='sha256:' + hashlib.sha256(manifest).hexdigest())])
        responses = [metadata, manifest, {'object': {'type': 'commit', 'sha': 'a' * 40}}, {'status': 'ahead'}]
        if mutate:
            mutate(responses)
        return [item if isinstance(item, bytes) else json.dumps(item).encode() for item in responses]

    def test_download_verifies_published_asset_tag_commit_and_main(self):
        with patch.object(deploy, 'public_request', side_effect=self.github()):
            self.assertEqual(release(), deploy.fetch_release(REPOSITORY, TAG))
        for mutate in (lambda r: r[0].update(draft=True),
                       lambda r: r[0]['assets'][0].update(digest='sha256:' + 'f' * 64),
                       lambda r: r[2]['object'].update(sha='b' * 40),
                       lambda r: r[3].update(status='diverged')):
            with self.subTest(mutate=mutate), patch.object(deploy, 'public_request', side_effect=self.github(mutate)), self.assertRaises(ValueError):
                deploy.fetch_release(REPOSITORY, TAG)

    def test_annotated_tag(self):
        values = self.github()
        values[2] = json.dumps({'object': {'type': 'tag', 'sha': 'b' * 40}}).encode()
        values.insert(3, json.dumps({'object': {'type': 'commit', 'sha': 'a' * 40}}).encode())
        with patch.object(deploy, 'public_request', side_effect=values):
            self.assertEqual(release(), deploy.fetch_release(REPOSITORY, TAG))


class SSHTests(unittest.TestCase):
    def test_remote_operations_reject_shell_and_excess_arguments(self):
        self.assertEqual('deploy ' + TAG, deploy.remote_command('deploy', TAG))
        self.assertEqual('rollback', deploy.remote_command('rollback'))
        for operation, tag in (('bash', ''), ('deploy', ''), ('deploy', 'v1.0.0; id'), ('deploy', '$(id)'),
                               ('rollback', TAG), ('status', 'anything')):
            with self.subTest(operation=operation, tag=tag), self.assertRaises(ValueError):
                deploy.remote_command(operation, tag)

    def test_client_pins_host_key_and_destroys_temporary_identity(self):
        environment = dict(DEPLOY_HOST='example.test', DEPLOY_USER='deploy', DEPLOY_PORT='2222',
                           DEPLOY_HOST_KEY='ssh-ed25519 YWJj',
                           DEPLOY_SSH_KEY='-----BEGIN OPENSSH PRIVATE KEY-----\nfake\n')
        paths = []

        def run(arguments, **kwargs):
            key = Path(arguments[arguments.index('-i') + 1])
            paths.append(key)
            self.assertEqual(0o600, key.stat().st_mode & 0o777)
            self.assertIn('StrictHostKeyChecking=yes', arguments)
            self.assertIn('HostKeyAlias=krktransit-production', arguments)
            self.assertNotIn('StrictHostKeyChecking=no', arguments)
            self.assertEqual('deploy ' + TAG, arguments[-1])
            self.assertEqual(subprocess.DEVNULL, kwargs['stdin'])
        with patch.object(deploy.subprocess, 'run', side_effect=run):
            deploy.ssh_client('deploy', TAG, environment)
        self.assertFalse(paths[0].exists())
        for name, value in (('DEPLOY_HOST', '-oProxyCommand=bad'), ('DEPLOY_USER', 'root;id'),
                            ('DEPLOY_PORT', '70000'), ('DEPLOY_HOST_KEY', 'anything'),
                            ('DEPLOY_SSH_KEY', 'password')):
            with self.subTest(name=name), self.assertRaises(ValueError):
                deploy.ssh_client('deploy', TAG, dict(environment, **{name: value}))

    def test_forced_dispatch_rejects_extra_words_before_starting_a_worker(self):
        with patch.object(deploy, 'require_root'), patch.dict(os.environ, SSH_ORIGINAL_COMMAND='deploy v1.0.0 bash'), patch.object(deploy.subprocess, 'run') as run:
            with self.assertRaises(ValueError):
                deploy.dispatch_ssh()
            run.assert_not_called()


class StateTests(unittest.TestCase):
    def test_operator_can_traverse_every_state_directory_under_umask_077(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            config = deploy.Config(root, root / 'state', 'fixture', REPOSITORY,
                                   SCRIPTS.parent / 'compose.deploy.yaml', root / 'backup', root / 'docker')
            previous = os.umask(0o077)
            try:
                deploy.prepare_state(config)
                bundle = deploy.Deployment(config).bundle({'release': release()})
            finally:
                os.umask(previous)
            for path in (config.state, config.state / 'releases', bundle):
                self.assertEqual(0o750, path.stat().st_mode & 0o777)
                self.assertEqual(root.stat().st_gid, path.stat().st_gid)
            for path in (bundle / 'release.env', bundle / 'compose.release.yaml'):
                self.assertEqual(0o640, path.stat().st_mode & 0o777)
            self.assertNotIn('${', (bundle / 'compose.release.yaml').read_text())

    def test_commands_use_explicit_env_files_backup_override_and_local_daemon(self):
        root = Path('/fixture')
        config = deploy.Config(root, root / 'state', 'fixture', REPOSITORY, root / 'override', root / 'backup', root / 'docker')
        with patch.dict(os.environ, DOCKER_CONTEXT='hostile', COMPOSE_FILE='bad.yaml', PUBLIC_API_IMAGE='bad-image'):
            commands = deploy.Commands(config)
        with patch.object(commands, 'execute', return_value='') as execute:
            commands.compose(root / 'release.env', 'config', '--hash', '*')
        args = execute.call_args.args[0]
        self.assertIn('unix:///var/run/docker.sock', args)
        for value in (str(root / '.env'), str(root / 'release.env'), str(root / 'compose.backup.yaml'), str(root / 'override')):
            self.assertIn(value, args)
        self.assertNotIn('DOCKER_CONTEXT', commands.environment)
        self.assertNotIn('COMPOSE_FILE', commands.environment)
        self.assertNotIn('PUBLIC_API_IMAGE', commands.environment)

    def test_signature_detects_runtime_edits_but_ignores_compose_file_selector(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            config = deploy.Config(root, root / 'state', 'fixture', REPOSITORY, root / 'override', root / 'backup', root / 'docker')
            for path in ('.env', 'compose.yaml', 'compose.backup.yaml', 'docker/redis/start.sh',
                         'docker/postgres/init-roles.sh', 'docker/postgres/grants.sql'):
                target = root / path
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_text('fixture\n')
            original = deploy.runtime_signature(config)
            (root / '.env').write_text('fixture\nCOMPOSE_FILE=compose.yaml:compose.backup.yaml:compose.release.yaml\n')
            self.assertEqual(original, deploy.runtime_signature(config))
            (root / 'compose.backup.yaml').write_text('changed')
            self.assertNotEqual(original, deploy.runtime_signature(config))

    def test_atomic_private_files_and_exclusive_lock(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            deploy.atomic_write(root / 'value', b'a')
            deploy.atomic_write(root / 'value', b'b')
            self.assertEqual(b'b', (root / 'value').read_bytes())
            self.assertEqual(0o600, (root / 'value').stat().st_mode & 0o777)
            with deploy.deployment_lock(root):
                with self.assertRaises(RuntimeError):
                    with deploy.deployment_lock(root):
                        pass
            with deploy.deployment_lock(root):
                pass

    def test_subprocess_failure_withholds_sensitive_output(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            config = deploy.Config(root, root / 'state', 'test', REPOSITORY, root / 'override', root / 'backup', root / 'docker')
            with self.assertRaises(deploy.CommandFailure) as error:
                deploy.Commands(config).execute([sys.executable, '-c', 'print("SECRET_RUNTIME_VALUE"); raise SystemExit(4)'])
            self.assertNotIn('SECRET_RUNTIME_VALUE', str(error.exception))
            with self.assertRaises(deploy.CommandFailure):
                deploy.Commands(config).execute([sys.executable, '-c', 'import time; time.sleep(20)'], timeout=0.02)


class FakeCommands:
    def __init__(self):
        self.images = {}
        self.calls = []
        self.fail_one_shot = False

    def docker(self, *args, **kwargs):
        self.calls.append(('docker', args))
        if args[:2] == ('image', 'inspect'):
            return json.dumps([{'Id': self.images[args[2]]}])
        if args[:2] == ('ps', '--all'):
            return 'owned-id'
        return ''

    def compose(self, environment, *args, **kwargs):
        self.calls.append(('compose', args))
        if args[0] == 'run' and self.fail_one_shot:
            raise deploy.CommandFailure('Migration failed.')
        return ''


class OverlayTests(unittest.TestCase):
    def test_overlay_never_changes_infrastructure_services(self):
        services = overlay_services(OVERLAY.read_text())
        self.assertEqual(set(APPLICATION_CONTAINERS), set(services))
        self.assertTrue(set(deploy.INFRASTRUCTURE).isdisjoint(services))

    def test_every_application_container_logs_to_journald(self):
        text = OVERLAY.read_text()
        self.assertIn('x-application-logging: &application-logging\n  driver: journald\n', text)
        for name, lines in overlay_services(text).items():
            with self.subTest(service=name):
                self.assertIn('logging: *application-logging', lines)

    def test_rendered_release_override_keeps_application_logging(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            config = deploy.Config(root, root / 'state', 'fixture', REPOSITORY, OVERLAY, root / 'backup', root / 'docker')
            deploy.prepare_state(config)
            rendered = (deploy.Deployment(config).bundle({'release': release()}) / 'compose.release.yaml').read_text()
        services = overlay_services(rendered)
        self.assertEqual(set(APPLICATION_CONTAINERS), set(services))
        for name, lines in services.items():
            with self.subTest(service=name):
                self.assertIn('logging: *application-logging', lines)
                self.assertIn(f'image: {release()["images"][MODULE_SERVICES.get(name, name)]}', lines)


@unittest.skipUnless(docker_compose_available(), 'docker compose is not available')
class ResolvedOverlayTests(unittest.TestCase):
    BASE = ('compose.yaml', 'compose.backup.yaml')

    def test_overlay_keeps_infrastructure_hashes(self):
        with tempfile.TemporaryDirectory() as name:
            base = compose_hashes(Path(name), *self.BASE)
            deployed = compose_hashes(Path(name), *self.BASE, 'compose.deploy.yaml')
        for service in (*deploy.INFRASTRUCTURE, 'database-grants'):
            with self.subTest(service=service):
                self.assertEqual(base[service], deployed[service])

    def test_overlay_resolves_journald_only_for_application_containers(self):
        with tempfile.TemporaryDirectory() as name:
            services = json.loads(resolved_compose(Path(name), *self.BASE, 'compose.deploy.yaml', extra=('--format', 'json')))['services']
        for service, definition in services.items():
            with self.subTest(service=service):
                expected = 'journald' if service in APPLICATION_CONTAINERS else 'json-file'
                self.assertEqual(expected, definition['logging']['driver'])


    def services(self, *settings):
        with tempfile.TemporaryDirectory() as name:
            return json.loads(resolved_compose(Path(name), *self.BASE, 'compose.deploy.yaml',
                                               extra=('--format', 'json'), settings=settings))['services']

    def test_only_the_public_api_publishes_a_port_and_only_on_loopback(self):
        published = {name: [port['host_ip'] for port in definition['ports']]
                     for name, definition in self.services().items() if definition.get('ports')}
        self.assertEqual({'public-api': ['127.0.0.1']}, published)

    def test_planner_stays_on_the_internal_network_within_its_limits(self):
        planner = self.services()['journey-planner']
        self.assertEqual(['grpc'], list(planner['networks']))
        self.assertEqual(str(1280 * 1024 ** 2), planner['mem_limit'])
        self.assertEqual('45s', planner['stop_grace_period'])
        self.assertGreater(planner['oom_score_adj'], 0)

    def test_planner_switches_reach_containers_only_when_set(self):
        switches = (('journey-planner', 'JOURNEY_PLANNER_FORECAST_MODE', 'SCHEDULE'),
                    ('public-api', 'PUBLIC_API_PLANNER_ENABLED', 'false'))
        unset, chosen = self.services(), self.services(*(f'{name}={value}' for _, name, value in switches))
        for service, name, value in switches:
            with self.subTest(name=name):
                self.assertIsNone(unset[service]['environment'].get(name))
                self.assertEqual(value, chosen[service]['environment'][name])


class EnvironmentFileTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.file = Path(temporary.name) / '.env'
        self.script = Path(temporary.name) / 'scripts' / 'generate-env.sh'
        self.script.parent.mkdir()
        shutil.copy(SCRIPTS / 'generate-env.sh', self.script)

    def generate(self):
        result = subprocess.run(['bash', str(self.script)], check=True, capture_output=True, text=True)
        return result.stdout + result.stderr

    def settings(self):
        return dict(line.split('=', 1) for line in self.file.read_text().splitlines())

    def test_every_required_secret_is_generated_and_listed_in_the_example(self):
        required = set(re.findall(r'\$\{([A-Z0-9_]+):\?run scripts/generate-env\.sh\}',
                                  (SCRIPTS.parent / 'compose.yaml').read_text()))
        self.generate()
        generated = self.settings()
        example = [line.split('=', 1)[0] for line in (SCRIPTS.parent / '.env.example').read_text().splitlines()]
        self.assertEqual(list(generated), example)
        self.assertLessEqual(required, set(generated))
        secrets = [generated[name] for name in required]
        self.assertEqual(len(secrets), len(set(secrets)))
        self.assertEqual(0o600, self.file.stat().st_mode & 0o777)

    def test_only_missing_secrets_are_added_to_an_existing_file(self):
        self.generate()
        complete = self.settings()
        kept = ''.join(f'{name}={value}\n' for name, value in complete.items()
                       if name not in ('JOURNEY_PLANNER_GRPC_TOKEN', 'PUBLIC_API_PROFILE')).rstrip('\n')
        self.file.write_text(kept)
        output = self.generate()
        updated = self.file.read_text()
        token = self.settings()['JOURNEY_PLANNER_GRPC_TOKEN']
        self.assertEqual(f'{kept}\nJOURNEY_PLANNER_GRPC_TOKEN={token}\n', updated)
        self.assertRegex(token, '^[0-9a-f]{64}$')
        self.assertIn('JOURNEY_PLANNER_GRPC_TOKEN', output)
        for value in self.settings().values():
            self.assertNotIn(value, output)
        self.assertEqual(0o600, self.file.stat().st_mode & 0o777)
        self.assertEqual('', self.generate())
        self.assertEqual(updated, self.file.read_text())


class DeploymentTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        root = Path(self.temporary.name)
        self.config = deploy.Config(root, root / 'state', 'test-deploy', REPOSITORY,
                                    SCRIPTS.parent / 'compose.deploy.yaml', root / 'backup.py', root / 'docker', stability_seconds=0)
        for name in deploy.RUNTIME_FILES:
            path = root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('fixture ' + name)
        (root / '.env').write_text('FIXTURE=1\n')
        self.config.state.mkdir()
        self.commands = FakeCommands()
        self.deployment = deploy.Deployment(self.config, self.commands)
        self.before = snapshot()
        self.history = {'schedule': [], 'stop-events': []}
        self.runtime_sha256 = deploy.runtime_fingerprint(root)
        baseline = release('v0.0.1')
        baseline['runtime_sha256'] = self.runtime_sha256
        self.record = dict(release=baseline, signature=deploy.runtime_signature(self.config), history=self.history)
        for service in deploy.SERVICES:
            self.commands.images[self.record['release']['images'][service]] = self.before[service]['image']
        self.deployment.commit(self.deployment.bundle(self.record))
        self.patches = [patch.object(self.deployment, 'snapshot', return_value=copy.deepcopy(self.before)),
                        patch.object(self.deployment, 'preflight'),
                        patch.object(self.deployment, 'configuration', return_value={s: v['hash'] for s, v in self.before.items()}),
                        patch.object(self.deployment, 'history', side_effect=lambda _: copy.deepcopy(self.history)),
                        patch.object(self.deployment, 'disk_guard'), patch.object(self.deployment, 'probe')]
        for item in self.patches:
            item.start()
            self.addCleanup(item.stop)
        self.logs = patch.object(deploy, 'log').start()
        self.addCleanup(patch.stopall)

    def target(self, services=()):
        target = release('v0.1.0')
        target['runtime_sha256'] = self.runtime_sha256
        for service in services:
            target['images'][service] = target['images'][service].replace('a' * 64, 'b' * 64)
            self.commands.images[target['images'][service]] = service + '-new-image'
        return target

    def execute(self, target, operation='deploy'):
        with patch.object(deploy, 'fetch_release', return_value=target):
            self.deployment.run(operation, target['version'] if operation != 'rollback' else '')

    def updates(self):
        return [args[-1] for kind, args in self.commands.calls if kind == 'compose' and args[0] == 'up']

    def test_noop_release_restarts_no_service(self):
        self.execute(self.target())
        self.assertEqual([], self.updates())
        self.assertEqual('v0.1.0', self.deployment.current()['release']['version'])
        self.assertFalse((self.config.state / 'pending.json').exists())

    def test_api_change_leaves_collector_and_infrastructure_untouched(self):
        self.execute(self.target(('public-api',)))
        self.assertEqual(['public-api'], self.updates())
        for kind, args in self.commands.calls:
            if kind == 'compose' and args[0] == 'up':
                for required in ('--no-deps', '--no-build', '--wait', 'never'):
                    self.assertIn(required, args)
        self.assertEqual(self.record, json.loads((self.config.state / 'previous' / 'record.json').read_text()))

    def test_migrations_use_matching_images_then_grants(self):
        self.execute(self.target(('schedule', 'stop-events')))
        jobs = [args[-1] for kind, args in self.commands.calls if kind == 'compose' and args[0] == 'run']
        self.assertEqual(['schedule-migrate', 'stop-events-migrate', 'database-grants'], jobs)
        self.assertEqual(['schedule', 'stop-events'], self.updates())
        self.assertEqual(3, len([1 for kind, args in self.commands.calls if kind == 'docker' and args[0] == 'rm']))

    def test_failed_migration_blocks_application_updates_and_cleans_job(self):
        self.commands.fail_one_shot = True
        with self.assertRaises(RuntimeError):
            self.execute(self.target(('schedule',)))
        self.assertEqual([], self.updates())
        self.assertEqual(self.record, self.deployment.current())
        self.assertFalse((self.config.state / 'pending.json').exists())
        self.assertTrue(any(kind == 'docker' and args[0] == 'rm' for kind, args in self.commands.calls))

    def test_failed_health_rolls_back_images_if_schema_is_unchanged(self):
        with patch.object(self.deployment, 'check_result', side_effect=[RuntimeError('Unhealthy.'), None]), self.assertRaises(RuntimeError):
            self.execute(self.target(('public-api',)))
        self.assertEqual(['public-api', 'public-api'], self.updates())
        self.assertEqual(self.record, self.deployment.current())
        self.assertFalse((self.config.state / 'pending.json').exists())

    def test_schema_change_disables_automatic_downgrade(self):
        histories = [self.history, {'schedule': [{'version': '2', 'success': True}], 'stop-events': []}]
        with patch.object(self.deployment, 'history', side_effect=[histories[0], histories[1], histories[1]]), patch.object(self.deployment, 'check_result', side_effect=RuntimeError('Unhealthy.')), self.assertRaises(RuntimeError):
            self.execute(self.target(('schedule',)))
        self.assertEqual(['schedule'], self.updates())
        self.assertTrue((self.config.state / 'pending.json').exists())

    def test_pending_operation_and_failed_backup_prevent_pull_or_update(self):
        deploy.write_json(self.config.state / 'pending.json', {})
        with self.assertRaises(RuntimeError):
            self.execute(self.target())
        self.assertEqual([], self.commands.calls)
        (self.config.state / 'pending.json').unlink()
        with patch.object(self.deployment, 'preflight', side_effect=RuntimeError('Backup stale.')), self.assertRaises(RuntimeError):
            self.execute(self.target())
        self.assertEqual([], self.commands.calls)

    def test_plan_never_pulls_or_mutates_containers(self):
        self.execute(self.target(('public-api',)), 'plan')
        self.assertEqual([], self.commands.calls)
        self.assertEqual(self.record, self.deployment.current())

    def test_preservation_detects_database_restart(self):
        changed = copy.deepcopy(self.before)
        changed['postgres']['started'] = 'after'
        self.deployment.snapshot.return_value = changed
        with self.assertRaises(RuntimeError):
            self.deployment.assert_preserved(self.before, ['public-api'])

    def test_manual_rollback_requires_same_schema(self):
        target = copy.deepcopy(self.record)
        target['history']['schedule'] = [{'version': 'other'}]
        bundle = self.deployment.bundle(target)
        deploy.atomic_link(self.config.state / 'previous', str(bundle.relative_to(self.config.state)))
        with self.assertRaises(RuntimeError):
            self.deployment.run('rollback')
        self.assertEqual([], self.updates())

    def test_all_changed_apps_update_in_dependency_order_with_collector_last(self):
        self.execute(self.target(tuple(deploy.SERVICES)))
        self.assertEqual(list(deploy.ORDER), self.updates())
        self.assertEqual('ingestion', self.updates()[-1])

    def test_unrecorded_database_change_blocks_deployment_before_pull(self):
        self.history['schedule'].append({'version': 'external', 'success': True})
        with self.assertRaises(RuntimeError):
            self.execute(self.target(('public-api',)))
        self.assertEqual([], self.commands.calls)

    def test_failed_automatic_recovery_keeps_pending_state(self):
        with patch.object(self.deployment, 'check_result', side_effect=RuntimeError('Unhealthy.')), self.assertRaises(RuntimeError):
            self.execute(self.target(('public-api',)))
        self.assertTrue((self.config.state / 'pending.json').exists())
        self.assertEqual(self.record, self.deployment.current())

    def test_infrastructure_configuration_drift_is_rejected(self):
        config = deploy.Deployment(self.config, self.commands)
        hashes = '\n'.join(name + ' ' + value['hash'] for name, value in self.before.items())
        with patch.object(self.commands, 'compose', return_value=hashes):
            self.assertEqual(self.before['postgres']['hash'], config.configuration(Path('/candidate'), self.before)['postgres'])
        with patch.object(self.commands, 'compose', return_value=hashes.replace('postgres-hash', 'changed')):
            with self.assertRaises(RuntimeError):
                config.configuration(Path('/candidate'), self.before)

    def test_runtime_mismatch_blocks_plan_and_deploy_before_pull_or_migration(self):
        target = self.target(('schedule',))
        target['runtime_sha256'] = 'f' * 64
        for operation in ('plan', 'deploy'):
            with self.subTest(operation=operation), self.assertRaisesRegex(RuntimeError, 'runtime configuration differs'):
                self.execute(target, operation)
        self.assertEqual([], self.commands.calls)
        self.assertFalse((self.config.state / 'pending.json').exists())

    def test_rollback_of_unhealthy_api_skips_disk_and_backup_checks(self):
        previous = copy.deepcopy(self.record)
        previous['release']['version'] = 'v0.0.0'
        previous['release']['images']['public-api'] = 'saved-local-api:previous'
        self.commands.images['saved-local-api:previous'] = 'previous-api-image'
        bundle = self.deployment.bundle(previous)
        deploy.atomic_link(self.config.state / 'previous', str(bundle.relative_to(self.config.state)))
        self.before['public-api']['health'] = 'unhealthy'
        self.deployment.snapshot.return_value = copy.deepcopy(self.before)
        self.deployment.disk_guard.side_effect = RuntimeError('No free space.')
        with patch.object(self.commands, 'execute', create=True, side_effect=RuntimeError('Backup stale.')) as backup:
            self.deployment.preflight.side_effect = lambda record, state, operation: deploy.Deployment.preflight(self.deployment, record, state, operation)
            with patch.object(self.deployment, 'check_result'):
                self.deployment.run('rollback')
        backup.assert_not_called()
        self.deployment.disk_guard.assert_not_called()
        self.assertEqual(['public-api'], self.updates())
        self.assertEqual('v0.0.0', self.deployment.current()['release']['version'])

    def test_deploy_can_replace_an_unhealthy_api_and_still_checks_backup(self):
        self.before['public-api']['health'] = 'unhealthy'
        self.deployment.snapshot.return_value = copy.deepcopy(self.before)
        self.deployment.preflight.side_effect = lambda record, state, operation: deploy.Deployment.preflight(self.deployment, record, state, operation)
        with patch.object(self.commands, 'execute', create=True, return_value='') as backup, patch.object(self.deployment, 'check_result'):
            self.execute(self.target(('public-api',)))
        backup.assert_called_once()
        self.deployment.disk_guard.assert_called()
        self.assertEqual(['public-api'], self.updates())

    def test_unhealthy_app_with_identical_image_is_explicitly_recreated(self):
        self.before['public-api']['health'] = 'unhealthy'
        self.deployment.snapshot.return_value = copy.deepcopy(self.before)
        with patch.object(self.deployment, 'check_result'):
            self.execute(self.target())
        self.assertEqual(['public-api'], self.updates())
        update = next(args for kind, args in self.commands.calls if kind == 'compose' and args[0] == 'up')
        self.assertIn('--force-recreate', update)

    def test_unhealthy_infrastructure_blocks_both_recovery_operations(self):
        for service in deploy.INFRASTRUCTURE:
            for operation in ('deploy', 'rollback'):
                state = copy.deepcopy(self.before)
                state[service]['health'] = 'unhealthy'
                with self.subTest(service=service, operation=operation), self.assertRaisesRegex(RuntimeError, 'unhealthy'):
                    deploy.Deployment.preflight(self.deployment, self.record, state, operation)
        self.assertEqual([], self.commands.calls)


if __name__ == '__main__':
    unittest.main()
