import json
import re
import unittest
from pathlib import Path

DASHBOARD = Path(__file__).resolve().parents[2] / 'ops' / 'grafana' / 'krktransit.json'
DATASOURCES = {'${DS_PROMETHEUS}', '${DS_LOKI}'}


def dashboard():
    return json.loads(DASHBOARD.read_text())


def variable(document, name):
    return next(item for item in document['templating']['list'] if item['name'] == name)


def targets(document):
    return [target for panel in document['panels'] for target in panel.get('targets', [])]


class GrafanaDashboardTests(unittest.TestCase):
    def test_queries_use_only_import_datasources(self):
        document = dashboard()
        self.assertEqual(DATASOURCES, {'${' + source['name'] + '}' for source in document['__inputs']})
        for target in targets(document):
            with self.subTest(expr=target['expr'][:60]):
                self.assertIn(target['datasource']['uid'], DATASOURCES)

    def test_endpoint_variable_lists_only_route_templates(self):
        routes = variable(dashboard(), 'route')['query'].split(',')
        self.assertIn('other', routes)
        for route in routes:
            with self.subTest(route=route):
                self.assertNotRegex(route, r'[0-9]{3,}')

    def test_api_queries_group_by_route_template(self):
        for target in targets(dashboard()):
            if 'host="api.krktransit.pl"' in target['expr']:
                with self.subTest(expr=target['expr'][:60]):
                    self.assertIn('label_format route=', target['expr'])
                    self.assertIn('route=~"${route:regex}"', target['expr'])
                    self.assertIn('line=~"${line}"', target['expr'])

    def test_access_log_queries_select_one_host(self):
        for target in targets(dashboard()):
            if '|= "\\"method\\""' in target['expr']:
                with self.subTest(expr=target['expr'][:60]):
                    self.assertRegex(target['expr'], r'host="(api\.)?krktransit\.pl"')

    def test_unwrapped_durations_drop_conversion_errors(self):
        for target in targets(dashboard()):
            if 'unwrap' in target['expr']:
                with self.subTest(expr=target['expr'][:60]):
                    self.assertIn('| unwrap duration | __error__="" [', target['expr'])

    def test_dashboard_holds_no_account_identifiers(self):
        text = DASHBOARD.read_text()
        self.assertIsNone(re.search(r'grafana\.net|glc_|"uid": "(?!\$\{|krktransit-overview)', text))


if __name__ == '__main__':
    unittest.main()
