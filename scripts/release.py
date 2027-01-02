#!/usr/bin/env python3
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import time
from urllib.parse import quote, urlencode
from urllib.error import HTTPError
from urllib.request import Request, urlopen
import uuid
import xml.etree.ElementTree as ET


SERVICES = {
    'public-api': ('public-api-service', 'PUBLIC_API_IMAGE'),
    'schedule': ('schedule-service', 'SCHEDULE_IMAGE'),
    'stop-events': ('stop-events-service', 'STOP_EVENTS_IMAGE'),
    'prediction': ('prediction-service', 'PREDICTION_IMAGE'),
    'live-vehicles': ('live-vehicles-service', 'LIVE_VEHICLES_IMAGE'),
    'ingestion': ('realtime-ingestion-service', 'INGESTION_IMAGE'),
    'journey-planner': ('journey-planner-service', 'JOURNEY_PLANNER_IMAGE'),
}
NAMESPACE = {'m': 'http://maven.apache.org/POM/4.0.0'}
TAG_PATTERN = r'v(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)(?:-[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?'
DIGEST_PATTERN = r'sha256:[a-f0-9]{64}'
PLATFORM = 'linux/amd64'
RUNTIME_FILES = ('compose.yaml', 'compose.backup.yaml', 'docker/redis/start.sh',
                 'docker/postgres/init-roles.sh', 'docker/postgres/grants.sql')


def checked(value, pattern, description):
    if not re.fullmatch(pattern, value):
        raise ValueError(f'Invalid {description}.')
    return value


def repository():
    return checked(os.environ['GITHUB_REPOSITORY'], r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', 'repository')


def version():
    value = checked(os.environ['RELEASE_TAG'], TAG_PATTERN, 'release tag; use vMAJOR.MINOR.PATCH with an optional prerelease suffix')
    if len(value) > 128:
        raise ValueError('Release tag is too long for a container tag.')
    return value


def commit():
    return checked(os.environ['GITHUB_SHA'], r'[a-f0-9]{40}', 'release commit')


def image(service):
    return f'ghcr.io/{repository().lower()}/{SERVICES[service][0]}'


def run(*arguments, **kwargs):
    return subprocess.run(arguments, check=True, text=True, **kwargs)


def git(*arguments):
    return run('git', *arguments, capture_output=True).stdout.strip()


def output(name, value):
    if '\n' in value or '\r' in value:
        raise ValueError('Workflow output must be a single line.')
    with Path(os.environ['GITHUB_OUTPUT']).open('a', encoding='utf-8') as stream:
        stream.write(f'{name}={value}\n')


def github_api(path, **query):
    address = f'https://api.github.com/{path}'
    if query:
        address += '?' + urlencode(query)
    request = Request(address, headers={
        'Authorization': f'Bearer {os.environ["GH_TOKEN"]}',
        'Accept': 'application/vnd.github+json',
        'X-GitHub-Api-Version': '2026-03-10',
        'User-Agent': 'krktransit-release',
    })
    with urlopen(request, timeout=30) as response:
        return json.load(response)


def github(path, **query):
    return github_api(f'repos/{repository()}/{path}', **query)


def package_exists(service):
    event = json.loads(Path(os.environ['GITHUB_EVENT_PATH']).read_text())
    owner_type = event['repository']['owner']['type']
    if owner_type not in {'User', 'Organization'}:
        raise ValueError('Unsupported repository owner type.')
    endpoint = 'orgs' if owner_type == 'Organization' else 'users'
    owner, name = repository().lower().split('/')
    package = quote(f'{name}/{SERVICES[service][0]}', safe='')
    try:
        github_api(f'{endpoint}/{owner}/packages/container/{package}')
    except HTTPError as error:
        if error.code == 404:
            return False
        raise
    return True


def successful_ci(runs, sha):
    matching = [item for item in runs if item.get('head_sha') == sha
                and item.get('event') == 'push' and item.get('head_branch') == 'main'
                and item.get('path') == '.github/workflows/ci.yml']
    if not matching:
        return False
    latest = max(matching, key=lambda item: (item['id'], item.get('run_attempt', 1)))
    if latest['status'] != 'completed':
        return False
    if latest.get('conclusion') != 'success':
        raise ValueError(f'CI for the release commit did not succeed: {latest.get("conclusion")}.')
    return True


def guard(timeout):
    tag, sha = version(), commit()
    event = json.loads(Path(os.environ['GITHUB_EVENT_PATH']).read_text())
    release = event['release']
    if event.get('action') != 'published' or release.get('draft') or release['tag_name'] != tag:
        raise ValueError('Only a published release can publish application images.')
    if git('rev-parse', 'HEAD') != sha or git('rev-parse', f'refs/tags/{tag}^{{commit}}') != sha:
        raise ValueError('The release tag no longer identifies the event commit.')
    run('git', 'merge-base', '--is-ancestor', sha, 'refs/remotes/origin/main')
    current = github(f'releases/{int(release["id"])}')
    if current['tag_name'] != tag or current.get('draft'):
        raise ValueError('Release metadata changed.')
    if current.get('immutable'):
        raise ValueError('This workflow attaches release.env after publication; the release must allow adding assets.')
    if any(asset['name'] == 'release.env' for asset in current['assets']):
        raise ValueError('This release already has an immutable release.env; publish a new version instead.')
    deadline = time.monotonic() + timeout
    while True:
        runs = github('actions/workflows/ci.yml/runs', event='push', branch='main',
                      head_sha=sha, per_page=100)['workflow_runs']
        if successful_ci(runs, sha):
            print(f'Existing main CI passed for {tag} at {sha}.')
            return
        if time.monotonic() >= deadline:
            raise ValueError('Timed out waiting for successful main CI for the exact release commit.')
        print('Waiting for main CI for the exact release commit.', flush=True)
        time.sleep(min(15, max(0, deadline - time.monotonic())))


def coordinate(value, project_group, parent_group):
    aliases = {'project.groupId': project_group, 'pom.groupId': project_group,
               'project.parent.groupId': parent_group, 'pom.parent.groupId': parent_group}
    def replace(match):
        if match[1] not in aliases:
            raise ValueError(f'Unsupported Maven coordinate property: {match[1]}.')
        return aliases[match[1]]
    expanded = re.sub(r'\$\{([^}]+)\}', replace, value or '')
    return checked(expanded, r'[A-Za-z0-9_.-]+', 'Maven coordinate')


def reactor():
    root = ET.parse('pom.xml').getroot()
    root_group = coordinate(root.findtext('m:groupId', namespaces=NAMESPACE)
                            or root.findtext('m:parent/m:groupId', namespaces=NAMESPACE), '', '')
    modules = [checked(node.text, r'[a-z][a-z0-9-]*', 'Maven module')
               for node in root.findall('m:modules/m:module', NAMESPACE)]
    projects, groups, parents = {}, {}, {}
    for module in modules:
        pom = ET.parse(Path(module) / 'pom.xml').getroot()
        if pom.findtext('m:artifactId', namespaces=NAMESPACE) != module:
            raise ValueError('Maven module directories must match their artifact IDs.')
        projects[module] = pom
        parents[module] = coordinate(pom.findtext('m:parent/m:groupId', namespaces=NAMESPACE)
                                     or root_group, root_group, root_group)
        groups[module] = coordinate(pom.findtext('m:groupId', namespaces=NAMESPACE)
                                    or parents[module], root_group, parents[module])
    local = {(groups[module], module): module for module in modules}
    dependencies = {module: set() for module in modules}
    for module, pom in projects.items():
        for node in pom.findall('.//m:dependencies/m:dependency', NAMESPACE):
            group = coordinate(node.findtext('m:groupId', namespaces=NAMESPACE), groups[module], parents[module])
            artifact = coordinate(node.findtext('m:artifactId', namespaces=NAMESPACE), groups[module], parents[module])
            if (group, artifact) in local:
                dependencies[module].add(local[group, artifact])
            elif group in groups.values():
                raise ValueError(f'Unknown local Maven dependency: {group}:{artifact}.')
    return dependencies


def closure(module, dependencies):
    selected, pending = set(), [module]
    while pending:
        current = pending.pop()
        if current not in dependencies:
            raise ValueError(f'Unknown local Maven dependency: {current}.')
        if current not in selected:
            selected.add(current)
            pending.extend(dependencies[current])
    return selected


def copy_sources(dockerfile):
    stages, sources, stage_count = set(), set(), 0
    for raw in Path(dockerfile).read_text().replace('\\\n', ' ').splitlines():
        line = raw.strip()
        parts = line.split(maxsplit=1)
        if not parts or parts[0].startswith('#'):
            continue
        instruction, body = parts[0], parts[1] if len(parts) == 2 else ''
        if instruction.upper() == 'FROM':
            stages.add(str(stage_count))
            stage_count += 1
            match = re.search(r'\sAS\s+(\S+)$', body, re.IGNORECASE)
            if match:
                stages.add(match[1])
        elif instruction.upper() == 'ADD':
            raise ValueError('ADD requires an explicit release input policy; use tracked local COPY sources.')
        elif instruction.upper() == 'COPY':
            from_stage = None
            while body.startswith('--'):
                flag, separator, body = body.partition(' ')
                if not separator:
                    raise ValueError('Invalid Docker COPY instruction.')
                if flag.startswith('--from='):
                    from_stage = flag.removeprefix('--from=')
                body = body.lstrip()
            if from_stage is not None:
                if from_stage not in stages:
                    raise ValueError('External COPY stages require an explicit release input policy.')
                continue
            entries = json.loads(body) if body.startswith('[') else shlex.split(body)
            if len(entries) < 2:
                raise ValueError('COPY must have a source and destination.')
            for entry in entries[:-1]:
                if not isinstance(entry, str) or re.search(r'[$*?\[\]]', entry) or Path(entry).is_absolute() or '..' in Path(entry).parts:
                    raise ValueError('Release COPY sources must be literal relative paths.')
                sources.add(Path(entry).as_posix())
    return sources


def inputs(service):
    module = SERVICES[service][0]
    paths = {'.dockerignore', '.github/workflows/release.yml', 'scripts/release.py'}
    if service == 'prediction':
        paths.add('prediction-service/Dockerfile')
        paths.update(copy_sources('prediction-service/Dockerfile'))
    else:
        dependencies = reactor()
        sources = copy_sources('Dockerfile')
        if not dependencies.keys() <= sources:
            raise ValueError('The Java Dockerfile must copy every reactor module.')
        paths.update({'Dockerfile', 'pom.xml'})
        paths.update(sources - dependencies.keys())
        paths.update(f'{item}/pom.xml' for item in dependencies)
        paths.update(closure(module, dependencies))
    listed = run('git', 'ls-files', '--cached', '--others', '--exclude-standard', '-z',
                 '--', *sorted(paths), capture_output=True).stdout.split('\0')
    files = sorted({path for path in listed if path and Path(path).parts[0] != 'target'
                    and not (len(Path(path).parts) > 1 and Path(path).parts[1] == 'target')
                    and not any(part in {
        '__pycache__', '.pytest_cache',
    } for part in Path(path).parts) and '/src/test/' not in path
                    and not path.startswith(('prediction-service/tests/', 'prediction-service/data/'))
                    and not path.endswith('.log')})
    if not files:
        raise ValueError('No image build inputs found.')
    return files


def fingerprint(service, epoch):
    digest = hashlib.sha256(json.dumps({'service': service, 'platform': PLATFORM, 'epoch': epoch},
                                       sort_keys=True).encode())
    for name in inputs(service):
        path = Path(name)
        if path.is_symlink() or not path.is_file():
            raise ValueError(f'Build inputs must be regular files: {name}.')
        metadata = {'path': name, 'executable': bool(path.stat().st_mode & 0o111),
                    'sha256': hashlib.sha256(path.read_bytes()).hexdigest()}
        digest.update(b'\0' + json.dumps(metadata, sort_keys=True).encode())
    return digest.hexdigest()


def plan(epoch):
    checked(epoch, r'[A-Za-z0-9_.-]{1,64}', 'image rebuild epoch')
    matrix = []
    for service, (module, _) in SERVICES.items():
        build_args = [f'IMAGE_REBUILD_EPOCH={epoch}']
        if service != 'prediction':
            build_args.append(f'SERVICE={module}')
        matrix.append({'service': service, 'image': image(service),
                       'dockerfile': 'prediction-service/Dockerfile' if service == 'prediction' else 'Dockerfile',
                       'build_args': '\n'.join(build_args),
                       'cache': f'{image(service)}:buildcache-{epoch}',
                       'fingerprint': fingerprint(service, epoch)})
    output('matrix', json.dumps({'include': matrix}, separators=(',', ':')))
    print(json.dumps(matrix, indent=2))


def inspect(reference, missing=False):
    result = subprocess.run(['docker', 'buildx', 'imagetools', 'inspect', '--format',
                             '{{json .Manifest}}', reference], capture_output=True, text=True, timeout=120)
    if result.returncode:
        if missing and re.search(r'manifest unknown|not found|no such manifest', result.stderr, re.IGNORECASE):
            return None
        raise ValueError(f'Cannot inspect image {reference}: {result.stderr[:800]}')
    descriptor = json.loads(result.stdout)
    return checked(descriptor['digest'], DIGEST_PATTERN, 'registry image digest')


def resolve(service, source_hash):
    checked(source_hash, r'[a-f0-9]{64}', 'image input fingerprint')
    digest = inspect(f'{image(service)}:input-{source_hash}', missing=True) if package_exists(service) else None
    output('exists', 'true' if digest else 'false')
    output('digest', digest or '')
    print(f'{service}: {"reusing existing image" if digest else "building changed inputs"}.')


def smoke(service, reference):
    run('docker', 'pull', reference, timeout=180)
    name = f'krk-release-smoke-{service}-{uuid.uuid4().hex[:12]}'
    options = ['docker', 'run', '--rm', '--name', name, '--network', 'none',
               '--read-only', '--memory', '768m', '--cpus', '1', '--env', 'OMP_NUM_THREADS=1']
    if service == 'prediction':
        command = ['--entrypoint', 'python', reference, '-c',
                   'from pathlib import Path; import krktransit_prediction.__main__; '
                   'from krktransit_prediction.adapter.bundle import load_bundle; '
                   'load_bundle(Path("/app/bundle"))']
    else:
        command = ['--entrypoint', 'java', reference, '--dry-run', '-jar', '/app/app.jar']
    try:
        run(*(options + command), timeout=120)
    finally:
        subprocess.run(['docker', 'rm', '--force', name], capture_output=True, timeout=30, check=False)


def record(service, source_hash, digest, directory):
    checked(source_hash, r'[a-f0-9]{64}', 'image input fingerprint')
    checked(digest, DIGEST_PATTERN, 'built or reused image digest')
    reference = f'{image(service)}@{digest}'
    if inspect(reference) != digest:
        raise ValueError('The registry returned an unexpected immutable image digest.')
    smoke(service, reference)
    release_reference = f'{image(service)}:{version()}'
    existing = inspect(release_reference, missing=True)
    if existing is not None and existing != digest:
        raise ValueError('Refusing to overwrite an existing version tag with different image content.')
    if existing is None:
        run('docker', 'buildx', 'imagetools', 'create', '--prefer-index=false',
            '--tag', release_reference, reference, timeout=120)
    if inspect(release_reference) != digest:
        raise ValueError('The version tag does not preserve the immutable image digest.')
    directory.mkdir(parents=True, exist_ok=True)
    payload = {'service': service, 'image': image(service), 'digest': digest,
               'fingerprint': source_hash, 'version': version(), 'commit': commit()}
    (directory / 'image-ref.json').write_text(json.dumps(payload) + '\n', encoding='utf-8')
    print(f'{service}: packaging smoke check passed; {reference}')


def runtime_fingerprint(root):
    digest = hashlib.sha256()
    for name in RUNTIME_FILES:
        path = root / name
        if path.is_symlink() or not path.is_file():
            raise ValueError(f'Runtime inputs must be regular files: {name}.')
        digest.update(name.encode() + b'\0' + path.read_bytes() + b'\0')
    return digest.hexdigest()


def manifest(directory, destination, root=Path('.')):
    records = {}
    for path in directory.rglob('image-ref.json'):
        item = json.loads(path.read_text())
        service = item['service']
        if service not in SERVICES or service in records:
            raise ValueError('Unexpected or duplicate image in release manifest.')
        if item['version'] != version() or item['commit'] != commit() or item['image'] != image(service):
            raise ValueError('Image record does not belong to this repository release.')
        checked(item['digest'], DIGEST_PATTERN, 'release image digest')
        checked(item['fingerprint'], r'[a-f0-9]{64}', 'image input fingerprint')
        records[service] = item
    if records.keys() != SERVICES.keys():
        raise ValueError('A release requires all seven application images.')
    lines = ['RELEASE_FORMAT=2', f'RELEASE_VERSION={version()}', f'RELEASE_COMMIT={commit()}',
             f'RELEASE_RUNTIME_SHA256={runtime_fingerprint(root)}']
    lines.extend(f'{key}={image(service)}@{records[service]["digest"]}'
                 for service, (_, key) in SERVICES.items())
    destination.write_text('\n'.join(lines) + '\n', encoding='utf-8')
    print(f'Complete immutable release manifest written to {destination}.')


def main():
    parser = argparse.ArgumentParser(description='Validate a tested release, reuse/build images and assemble immutable application references.')
    commands = parser.add_subparsers(dest='command', required=True)
    guard_parser = commands.add_parser('guard')
    guard_parser.add_argument('--timeout', type=int, default=1200)
    plan_parser = commands.add_parser('plan')
    plan_parser.add_argument('--epoch', default='0')
    resolve_parser = commands.add_parser('resolve')
    resolve_parser.add_argument('service', choices=SERVICES)
    resolve_parser.add_argument('fingerprint')
    record_parser = commands.add_parser('record')
    record_parser.add_argument('service', choices=SERVICES)
    record_parser.add_argument('fingerprint')
    record_parser.add_argument('--directory', type=Path, required=True)
    manifest_parser = commands.add_parser('manifest')
    manifest_parser.add_argument('directory', type=Path)
    manifest_parser.add_argument('destination', type=Path)
    args = parser.parse_args()
    if args.command == 'guard':
        guard(args.timeout)
    elif args.command == 'plan':
        plan(args.epoch)
    elif args.command == 'resolve':
        resolve(args.service, args.fingerprint)
    elif args.command == 'record':
        record(args.service, args.fingerprint, os.environ['IMAGE_DIGEST'], args.directory)
    else:
        manifest(args.directory, args.destination)


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, KeyError, subprocess.SubprocessError, ET.ParseError) as error:
        print(f'Release failed: {error}', file=sys.stderr)
        sys.exit(1)
