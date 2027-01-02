import contextlib
import importlib.util
from io import StringIO
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location('release', ROOT / 'scripts/release.py')
release = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(release)
DIGEST = 'sha256:' + 'a' * 64
OTHER_DIGEST = 'sha256:' + 'b' * 64
SHA = 'c' * 40
ENVIRONMENT = {'GITHUB_REPOSITORY': 'example/Transit', 'GITHUB_SHA': SHA, 'RELEASE_TAG': 'v1.2.3'}


class ImageInputsTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.chdir = contextlib.chdir(self.root)
        self.chdir.__enter__()
        self.addCleanup(self.chdir.__exit__, None, None, None)
        subprocess.run(['git', 'init', '--quiet'], check=True, capture_output=True)
        for name in ('pom.xml', '.dockerignore', 'Dockerfile', 'prediction-service/Dockerfile',
                     '.github/workflows/release.yml', 'scripts/release.py'):
            self.write(name, (ROOT / name).read_bytes())
        for module in release.SERVICES.values():
            self.write(module[0] + '/src/main/fixture.txt', module[0])
        pom = ET.parse(ROOT / 'pom.xml').getroot()
        for node in pom.findall('m:modules/m:module', release.NAMESPACE):
            module = node.text
            self.write(module + '/pom.xml', (ROOT / module / 'pom.xml').read_bytes())
            self.write(module + '/src/main/fixture.txt', module)
            self.write(module + '/src/main/proto/fixture.proto', module)
        self.write('prediction-service/bundle/model.txt', 'model')
        self.write('prediction-service/src/main.py', 'import sys')

    def write(self, name, data):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data.encode() if isinstance(data, str) else data)

    def fingerprints(self, epoch='0'):
        return {service: release.fingerprint(service, epoch) for service in release.SERVICES}

    def assert_changes(self, path, expected):
        before = self.fingerprints()
        self.write(path, 'changed build input')
        after = self.fingerprints()
        self.assertEqual({name for name in before if before[name] != after[name]}, expected)

    def test_api_change_preserves_ingestion_and_other_images(self):
        self.assert_changes('public-api-service/src/main/fixture.txt', {'public-api'})

    def test_realtime_contract_rebuilds_its_three_consumers(self):
        self.assert_changes('realtime-contracts/src/main/proto/fixture.proto',
                            {'ingestion', 'live-vehicles', 'stop-events'})

    def test_schedule_contract_rebuilds_all_consumers(self):
        self.assert_changes('schedule-contracts/src/main/proto/fixture.proto',
                            {'schedule', 'stop-events', 'public-api', 'journey-planner'})

    def test_stop_contract_rebuilds_python_and_java_consumers(self):
        self.assert_changes('stop-events-contracts/src/main/proto/fixture.proto',
                            {'stop-events', 'public-api', 'prediction'})

    def test_prediction_contract_rebuilds_api_and_prediction(self):
        self.assert_changes('prediction-contracts/src/main/proto/fixture.proto',
                            {'public-api', 'prediction'})

    def test_planner_contract_rebuilds_the_planner(self):
        self.assert_changes('journey-planner-contracts/src/main/proto/fixture.proto', {'journey-planner'})

    def test_schedule_core_only_rebuilds_schedule(self):
        self.assert_changes('schedule-core/src/main/fixture.txt', {'schedule'})

    def test_model_bundle_only_rebuilds_prediction(self):
        self.assert_changes('prediction-service/bundle/model.txt', {'prediction'})

    def test_java_base_or_recipe_change_rebuilds_java_images(self):
        before = self.fingerprints()
        self.write('Dockerfile', (self.root / 'Dockerfile').read_bytes() + b'\nARG RECIPE_CHANGE=1\n')
        after = self.fingerprints()
        self.assertEqual({name for name in before if before[name] != after[name]},
                         set(release.SERVICES) - {'prediction'})

    def test_python_base_or_recipe_change_only_rebuilds_prediction(self):
        before = self.fingerprints()
        path = 'prediction-service/Dockerfile'
        self.write(path, (self.root / path).read_bytes() + b'\nENV RECIPE_CHANGE=1\n')
        after = self.fingerprints()
        self.assertEqual({name for name in before if before[name] != after[name]}, {'prediction'})

    def test_java_package_named_target_is_a_build_input(self):
        self.assert_changes('public-api-service/src/main/java/pl/krktransit/target/Endpoint.java', {'public-api'})

    def test_source_resource_named_target_is_a_build_input(self):
        self.assert_changes('prediction-service/src/krktransit_prediction/target/config.json', {'prediction'})

    def test_standard_maven_group_aliases_preserve_contract_dependencies(self):
        path = 'realtime-ingestion-service/pom.xml'
        original = (self.root / path).read_bytes()
        source = 'realtime-contracts/src/main/proto/fixture.proto'
        for alias in ('project.groupId', 'pom.groupId', 'project.parent.groupId', 'pom.parent.groupId'):
            pom = ET.fromstring(original)
            for dependency in pom.findall('.//m:dependencies/m:dependency', release.NAMESPACE):
                group = dependency.find('m:groupId', release.NAMESPACE)
                if group.text == 'pl.krktransit':
                    group.text = '${' + alias + '}'
            self.write(path, ET.tostring(pom))
            self.write(source, 'original contract')
            with self.subTest(alias=alias):
                self.assert_changes(source, {'ingestion', 'live-vehicles', 'stop-events'})

    def test_unknown_maven_coordinate_property_fails_instead_of_skipping_dependencies(self):
        path = 'realtime-ingestion-service/pom.xml'
        pom = ET.parse(self.root / path).getroot()
        for dependency in pom.findall('.//m:dependencies/m:dependency', release.NAMESPACE):
            group = dependency.find('m:groupId', release.NAMESPACE)
            if group.text == 'pl.krktransit':
                group.text = '${unresolved.group}'
        self.write(path, ET.tostring(pom))
        with self.assertRaisesRegex(ValueError, 'Unsupported Maven coordinate property'):
            release.fingerprint('ingestion', '0')

    def test_new_java_copy_source_is_automatically_fingerprinted(self):
        self.write('Dockerfile', (self.root / 'Dockerfile').read_bytes() + b'\nCOPY extra-config /extra-config\n')
        self.write('extra-config', 'original')
        self.assert_changes('extra-config', set(release.SERVICES) - {'prediction'})

    def test_new_python_json_copy_source_is_automatically_fingerprinted(self):
        path = 'prediction-service/Dockerfile'
        self.write(path, (self.root / path).read_bytes() + b'\nCOPY ["extra-config", "/extra-config"]\n')
        self.write('extra-config', 'original')
        self.assert_changes('extra-config', {'prediction'})

    def test_unsupported_external_copy_and_wildcard_sources_fail_closed(self):
        path = 'prediction-service/Dockerfile'
        original = (self.root / path).read_bytes()
        for instruction in (b'COPY --from=external:latest /file /file', b'COPY extra-*.json /extra/'):
            self.write(path, original + b'\n' + instruction + b'\n')
            with self.subTest(instruction=instruction), self.assertRaises(ValueError):
                release.fingerprint('prediction', '0')

    def test_missing_java_copy_module_is_rejected(self):
        path = 'Dockerfile'
        content = (self.root / path).read_text().replace('COPY realtime-contracts realtime-contracts\n', '')
        self.write(path, content)
        with self.assertRaisesRegex(ValueError, 'every reactor module'):
            release.fingerprint('ingestion', '0')

    def test_module_descriptor_changes_invalidate_java_reactor(self):
        path = 'schedule-core/pom.xml'
        before = self.fingerprints()
        self.write(path, (self.root / path).read_bytes() + b'\n')
        after = self.fingerprints()
        self.assertEqual({name for name in before if before[name] != after[name]},
                         set(release.SERVICES) - {'prediction'})

    def test_module_build_resources_outside_src_are_included(self):
        self.assert_changes('public-api-service/assembly/descriptor.xml', {'public-api'})

    def test_runtime_directory_named_data_is_not_ignored(self):
        self.assert_changes('prediction-service/src/krktransit_prediction/data/config.json', {'prediction'})

    def test_ignored_build_outputs_tests_and_local_data_do_not_change_images(self):
        before = self.fingerprints()
        for path in ('public-api-service/target/output.jar', 'public-api-service/src/test/Test.java',
                     'prediction-service/tests/test_example.py', 'prediction-service/data/local.db',
                     'prediction-service/src/__pycache__/module.pyc', 'public-api-service/app.log'):
            self.write(path, 'ignored')
        self.assertEqual(before, self.fingerprints())

    def test_global_ignore_change_invalidates_every_image(self):
        self.assert_changes('.dockerignore', set(release.SERVICES))

    def test_rebuild_epoch_invalidates_every_image(self):
        before, after = self.fingerprints('0'), self.fingerprints('security-refresh-1')
        self.assertEqual({name for name in before if before[name] != after[name]}, set(release.SERVICES))

    def test_failed_intermediate_release_cannot_hide_source_changes(self):
        deployed = self.fingerprints()
        self.write('public-api-service/src/main/fixture.txt', 'change in failed release')
        failed = self.fingerprints()
        self.write('schedule-core/src/main/fixture.txt', 'next release change')
        next_release = self.fingerprints()
        self.assertNotEqual(deployed['public-api'], next_release['public-api'])
        self.assertEqual(failed['public-api'], next_release['public-api'])
        self.assertNotEqual(failed['schedule'], next_release['schedule'])

    def test_unknown_local_dependency_fails_closed(self):
        with self.assertRaises(ValueError):
            release.closure('service', {'service': {'missing-module'}})

    def test_symlink_inputs_are_rejected(self):
        (self.root / 'public-api-service/src/main/link').symlink_to('/etc/hostname')
        with self.assertRaises(ValueError):
            release.fingerprint('public-api', '0')


class ReleaseGateTest(unittest.TestCase):
    def ci_run(self, **overrides):
        return {'id': 42, 'head_sha': SHA, 'event': 'push', 'head_branch': 'main',
                'path': '.github/workflows/ci.yml', 'status': 'completed',
                'conclusion': 'success', **overrides}

    def test_exact_main_push_success_is_accepted(self):
        self.assertTrue(release.successful_ci([self.ci_run()], SHA))

    def test_pr_merge_group_other_commit_and_other_workflow_do_not_authorize_release(self):
        for override in ({'event': 'pull_request'}, {'event': 'merge_group'},
                         {'head_sha': 'd' * 40}, {'head_branch': 'feature'},
                         {'path': '.github/workflows/other.yml'}):
            with self.subTest(override=override):
                self.assertFalse(release.successful_ci([self.ci_run(**override)], SHA))

    def test_newest_failed_or_cancelled_run_does_not_fall_back_to_old_success(self):
        for conclusion in ('failure', 'cancelled', 'skipped', None):
            with self.subTest(conclusion=conclusion), self.assertRaises(ValueError):
                release.successful_ci([self.ci_run(id=1), self.ci_run(conclusion=conclusion)], SHA)

    def test_running_or_missing_ci_requires_waiting(self):
        self.assertFalse(release.successful_ci([], SHA))
        self.assertFalse(release.successful_ci([self.ci_run(status='in_progress')], SHA))

    def test_invalid_tags_and_shell_injection_are_rejected(self):
        for tag in ('latest', 'v1.2', 'v01.2.3', 'v1.2.3+build', 'v1.2.3;id', 'v1.2.3\nX=Y'):
            with self.subTest(tag=tag), patch.dict(os.environ, {'RELEASE_TAG': tag}), self.assertRaises(ValueError):
                release.version()

    def test_semantic_versions_and_prereleases_are_accepted(self):
        for tag in ('v0.1.0', 'v1.2.3', 'v1.2.3-rc.1'):
            with self.subTest(tag=tag), patch.dict(os.environ, {'RELEASE_TAG': tag}):
                self.assertEqual(release.version(), tag)

    def test_existing_release_manifest_is_not_overwritten(self):
        with tempfile.TemporaryDirectory() as directory:
            event = Path(directory) / 'event.json'
            event.write_text(json.dumps({'action': 'published', 'release': {'id': 7, 'tag_name': 'v1.2.3'}}))
            with patch.dict(os.environ, ENVIRONMENT | {'GITHUB_EVENT_PATH': str(event)}), \
                    patch.object(release, 'git', return_value=SHA), patch.object(release, 'run'), \
                    patch.object(release, 'github', return_value={'tag_name': 'v1.2.3', 'assets': [{'name': 'release.env'}]}), \
                    self.assertRaisesRegex(ValueError, 'already has'):
                release.guard(0)

    def test_moved_tag_is_rejected_before_publication(self):
        with tempfile.TemporaryDirectory() as directory:
            event = Path(directory) / 'event.json'
            event.write_text(json.dumps({'action': 'published', 'release': {'id': 7, 'tag_name': 'v1.2.3'}}))
            with patch.dict(os.environ, ENVIRONMENT | {'GITHUB_EVENT_PATH': str(event)}), \
                    patch.object(release, 'git', side_effect=[SHA, 'd' * 40]), \
                    self.assertRaisesRegex(ValueError, 'no longer'):
                release.guard(0)

    def test_locked_release_is_rejected_before_building_images(self):
        with tempfile.TemporaryDirectory() as directory:
            event = Path(directory) / 'event.json'
            event.write_text(json.dumps({'action': 'published', 'release': {'id': 7, 'tag_name': 'v1.2.3'}}))
            with patch.dict(os.environ, ENVIRONMENT | {'GITHUB_EVENT_PATH': str(event)}), \
                    patch.object(release, 'git', return_value=SHA), patch.object(release, 'run'), \
                    patch.object(release, 'github', return_value={'tag_name': 'v1.2.3', 'assets': [], 'immutable': True}), \
                    self.assertRaisesRegex(ValueError, 'allow adding assets'):
                release.guard(0)

    def test_guard_accepts_only_an_eligible_release_with_existing_ci_success(self):
        with tempfile.TemporaryDirectory() as directory:
            event = Path(directory) / 'event.json'
            event.write_text(json.dumps({'action': 'published', 'release': {'id': 7, 'tag_name': 'v1.2.3'}}))
            with patch.dict(os.environ, ENVIRONMENT | {'GITHUB_EVENT_PATH': str(event)}), \
                    patch.object(release, 'git', return_value=SHA), patch.object(release, 'run') as command, \
                    patch.object(release, 'github', side_effect=[{'tag_name': 'v1.2.3', 'assets': []},
                                                               {'workflow_runs': [self.ci_run()]}]):
                release.guard(0)
            command.assert_called_once_with('git', 'merge-base', '--is-ancestor', SHA, 'refs/remotes/origin/main')

    def test_missing_ci_fails_after_bounded_wait(self):
        with tempfile.TemporaryDirectory() as directory:
            event = Path(directory) / 'event.json'
            event.write_text(json.dumps({'action': 'published', 'release': {'id': 7, 'tag_name': 'v1.2.3'}}))
            with patch.dict(os.environ, ENVIRONMENT | {'GITHUB_EVENT_PATH': str(event)}), \
                    patch.object(release, 'git', return_value=SHA), patch.object(release, 'run'), \
                    patch.object(release, 'github', side_effect=[{'tag_name': 'v1.2.3', 'assets': []}, {'workflow_runs': []}]), \
                    patch.object(release.time, 'sleep') as sleep, self.assertRaisesRegex(ValueError, 'Timed out'):
                release.guard(0)
            sleep.assert_not_called()

    def test_commit_outside_main_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            event = Path(directory) / 'event.json'
            event.write_text(json.dumps({'action': 'published', 'release': {'id': 7, 'tag_name': 'v1.2.3'}}))
            with patch.dict(os.environ, ENVIRONMENT | {'GITHUB_EVENT_PATH': str(event)}), \
                    patch.object(release, 'git', return_value=SHA), \
                    patch.object(release, 'run', side_effect=subprocess.CalledProcessError(1, ['git'])), \
                    self.assertRaises(subprocess.CalledProcessError):
                release.guard(0)


class RegistryTest(unittest.TestCase):
    def test_epoch_reaches_docker_arguments_and_has_its_own_registry_cache(self):
        matrices = []
        with patch.dict(os.environ, ENVIRONMENT), patch.object(release, 'fingerprint', return_value='f' * 64):
            for epoch in ('0', 'security-refresh-1'):
                with patch.object(release, 'output') as output, patch('sys.stdout', new_callable=StringIO):
                    release.plan(epoch)
                matrix = json.loads(output.call_args.args[1])['include']
                self.assertEqual(len(matrix), 7)
                for item in matrix:
                    args = dict(line.split('=', 1) for line in item['build_args'].splitlines())
                    self.assertEqual(args['IMAGE_REBUILD_EPOCH'], epoch)
                    self.assertTrue(item['cache'].endswith(':buildcache-' + epoch))
                matrices.append({item['service']: item['cache'] for item in matrix})
        self.assertTrue(all(matrices[0][name] != matrices[1][name] for name in release.SERVICES))

    def test_first_publication_skips_registry_cache_lookup_for_a_missing_package(self):
        with patch.dict(os.environ, ENVIRONMENT), patch.object(release, 'package_exists', return_value=False), \
                patch.object(release, 'inspect') as inspect, patch.object(release, 'output') as output:
            release.resolve('ingestion', 'f' * 64)
        inspect.assert_not_called()
        self.assertIn(unittest.mock.call('exists', 'false'), output.call_args_list)

    def test_existing_input_reference_is_reused(self):
        with patch.dict(os.environ, ENVIRONMENT), patch.object(release, 'package_exists', return_value=True), \
                patch.object(release, 'inspect', return_value=DIGEST), patch.object(release, 'output') as output:
            release.resolve('ingestion', 'f' * 64)
        self.assertIn(unittest.mock.call('exists', 'true'), output.call_args_list)
        self.assertIn(unittest.mock.call('digest', DIGEST), output.call_args_list)

    def test_only_a_missing_package_is_a_bootstrap_cache_miss(self):
        with tempfile.TemporaryDirectory() as directory:
            event = Path(directory) / 'event.json'
            event.write_text(json.dumps({'repository': {'owner': {'type': 'User'}}}))
            with patch.dict(os.environ, ENVIRONMENT | {'GITHUB_EVENT_PATH': str(event)}):
                with patch.object(release, 'github_api', side_effect=HTTPError('https://api.github.com', 404, 'missing', {}, None)):
                    self.assertFalse(release.package_exists('ingestion'))
                for status in (401, 403, 429, 500):
                    with self.subTest(status=status), \
                            patch.object(release, 'github_api', side_effect=HTTPError('https://api.github.com', status, 'failed', {}, None)), \
                            self.assertRaises(HTTPError):
                        release.package_exists('ingestion')

    def test_missing_manifest_allows_a_build(self):
        result = subprocess.CompletedProcess([], 1, '', 'ERROR: manifest unknown')
        with patch.object(subprocess, 'run', return_value=result):
            self.assertIsNone(release.inspect('example:input', missing=True))

    def test_network_and_authentication_failures_are_not_cache_misses(self):
        for error in ('connection timed out', 'unauthorized: authentication required', 'TLS handshake failed'):
            result = subprocess.CompletedProcess([], 1, '', error)
            with self.subTest(error=error), patch.object(subprocess, 'run', return_value=result), self.assertRaises(ValueError):
                release.inspect('example:input', missing=True)

    def test_registry_digest_is_validated(self):
        for digest in ('latest', DIGEST + '\nINJECTED=yes'):
            result = subprocess.CompletedProcess([], 0, json.dumps({'digest': digest}), '')
            with patch.object(subprocess, 'run', return_value=result), self.assertRaises(ValueError):
                release.inspect('example:input')

    def test_reused_image_is_versioned_by_its_original_digest(self):
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, ENVIRONMENT), \
                patch.object(release, 'inspect', side_effect=[DIGEST, None, DIGEST]), \
                patch.object(release, 'smoke') as smoke, patch.object(release, 'run') as command:
            release.record('ingestion', 'f' * 64, DIGEST, Path(directory))
            expected = release.image('ingestion') + '@' + DIGEST
            smoke.assert_called_once_with('ingestion', expected)
            self.assertIn(expected, command.call_args.args)
            payload = json.loads((Path(directory) / 'image-ref.json').read_text())
            self.assertEqual(payload['digest'], DIGEST)

    def test_existing_version_tag_cannot_be_replaced(self):
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, ENVIRONMENT), \
                patch.object(release, 'inspect', side_effect=[DIGEST, OTHER_DIGEST]), \
                patch.object(release, 'smoke'), patch.object(release, 'run') as command, \
                self.assertRaisesRegex(ValueError, 'overwrite'):
            release.record('ingestion', 'f' * 64, DIGEST, Path(directory))
        command.assert_not_called()

    def test_failed_smoke_check_does_not_publish_version_tag(self):
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, ENVIRONMENT), \
                patch.object(release, 'inspect', return_value=DIGEST), \
                patch.object(release, 'smoke', side_effect=ValueError('bad bundle')), \
                patch.object(release, 'run') as command, self.assertRaises(ValueError):
            release.record('prediction', 'f' * 64, DIGEST, Path(directory))
        command.assert_not_called()


class ManifestTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.environment = patch.dict(os.environ, ENVIRONMENT)
        self.environment.start()
        self.addCleanup(self.environment.stop)
        for name in release.RUNTIME_FILES:
            path = self.root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes((ROOT / name).read_bytes())
        for service in release.SERVICES:
            folder = self.root / service
            folder.mkdir()
            (folder / 'image-ref.json').write_text(json.dumps({
                'service': service, 'image': release.image(service), 'digest': DIGEST,
                'fingerprint': 'f' * 64, 'version': 'v1.2.3', 'commit': SHA,
            }))

    def test_complete_manifest_contains_seven_immutable_images_and_no_infrastructure(self):
        output = self.root / 'release.env'
        release.manifest(self.root, output, root=self.root)
        values = dict(line.split('=', 1) for line in output.read_text().splitlines())
        self.assertEqual(len(values), 11)
        self.assertEqual(values['RELEASE_FORMAT'], '2')
        self.assertEqual(values['RELEASE_RUNTIME_SHA256'], release.runtime_fingerprint(self.root))
        self.assertEqual(values['RELEASE_COMMIT'], SHA)
        self.assertTrue(all(values[key].endswith('@' + DIGEST) for _, key in release.SERVICES.values()))
        self.assertNotIn('POSTGRES_IMAGE', values)
        self.assertNotIn('REDIS_IMAGE', values)

    def test_manifest_round_trips_through_the_deployment_parser(self):
        import sys
        sys.path.insert(0, str(ROOT / 'scripts'))
        import deploy
        destination = self.root / 'release.env'
        release.manifest(self.root, destination, root=self.root)
        parsed = deploy.parse_manifest(destination.read_bytes(), ENVIRONMENT['GITHUB_REPOSITORY'], ENVIRONMENT['RELEASE_TAG'])
        self.assertEqual(release.runtime_fingerprint(self.root), parsed['runtime_sha256'])
        self.assertEqual(SHA, parsed['commit'])

    def test_runtime_hash_covers_each_runtime_file_and_excludes_secrets(self):
        baseline = release.runtime_fingerprint(self.root)
        (self.root / '.env').write_text('POSTGRES_PASSWORD=fixture-secret-one\n')
        self.assertEqual(baseline, release.runtime_fingerprint(self.root))
        (self.root / '.env').write_text('POSTGRES_PASSWORD=fixture-secret-two\n')
        self.assertEqual(baseline, release.runtime_fingerprint(self.root))
        for name in release.RUNTIME_FILES:
            path = self.root / name
            original = path.read_bytes()
            path.write_bytes(original + b'\nchanged\n')
            with self.subTest(name=name):
                self.assertNotEqual(baseline, release.runtime_fingerprint(self.root))
            path.write_bytes(original)
        (self.root / 'docker/postgres/grants.sql').unlink()
        with self.assertRaises(ValueError):
            release.runtime_fingerprint(self.root)

    def test_incomplete_release_is_rejected(self):
        (self.root / 'schedule/image-ref.json').unlink()
        with self.assertRaisesRegex(ValueError, 'all seven'):
            release.manifest(self.root, self.root / 'release.env')

    def test_duplicate_service_is_rejected(self):
        (self.root / 'duplicate').mkdir()
        (self.root / 'duplicate/image-ref.json').write_bytes((self.root / 'ingestion/image-ref.json').read_bytes())
        with self.assertRaisesRegex(ValueError, 'duplicate'):
            release.manifest(self.root, self.root / 'release.env')

    def test_wrong_commit_repository_version_and_mutable_reference_are_rejected(self):
        path = self.root / 'ingestion/image-ref.json'
        original = json.loads(path.read_text())
        for field, value in (('commit', 'e' * 40), ('image', 'ghcr.io/attacker/image'),
                             ('version', 'v9.9.9'), ('digest', 'latest')):
            path.write_text(json.dumps(original | {field: value}))
            with self.subTest(field=field), self.assertRaises(ValueError):
                release.manifest(self.root, self.root / 'release.env')


if __name__ == '__main__':
    unittest.main()
