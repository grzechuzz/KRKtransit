import json
import re
import unittest
from pathlib import Path

OPS = Path(__file__).resolve().parents[2] / 'ops'
DASHBOARD = OPS / 'grafana' / 'krktransit.json'
HEALTH_DASHBOARDS = [OPS / 'grafana' / 'backend.json', OPS / 'grafana' / 'data-quality.json',
                     OPS / 'grafana' / 'prediction-quality.json']
ALERTS = OPS / 'grafana' / 'alerts.json'
PLACEHOLDERS = {'${DS_PROMETHEUS}', '${DS_LOKI}'}
ACCOUNT_MARKERS = re.compile(r'grafana\.net|glc_|discord(app)?\.com|r2\.cloudflarestorage\.com|hooks?/[0-9]')


def alert_rules():
    return [rule for group in json.loads(ALERTS.read_text())['groups'] for rule in group['rules']]


class ObservabilityConfigTests(unittest.TestCase):
    def test_dashboard_queries_use_import_placeholders(self):
        panels = json.loads(DASHBOARD.read_text())['panels']
        sources = {target['datasource']['uid'] for panel in panels for target in panel.get('targets', [])}
        self.assertEqual(PLACEHOLDERS, sources)

    def test_health_dashboards_query_loki_through_its_placeholder(self):
        for path in HEALTH_DASHBOARDS:
            with self.subTest(path=path.name):
                panels = json.loads(path.read_text())['panels']
                sources = {target['datasource']['uid'] for panel in panels for target in panel.get('targets', [])}
                self.assertEqual({'${DS_LOKI}'}, sources)

    def test_alert_queries_use_placeholders(self):
        sources = {query['datasourceUid'] for rule in alert_rules() for query in rule['data']}
        self.assertEqual(PLACEHOLDERS | {'__expr__'}, sources)

    def test_absence_alerts_fire_on_missing_data(self):
        states = {rule['title']: rule['noDataState'] for rule in alert_rules()}
        self.assertEqual('Alerting', states['Alloy sends no data'])
        self.assertEqual('Alerting', states['Backup check not OK'])
        self.assertEqual('Alerting', states['Planner timetable outdated'])
        for service in ('schedule', 'stop-events', 'live-vehicles', 'ingestion', 'prediction', 'journey-planner',
                        'public-api'):
            self.assertEqual('Alerting', states[f'{service} stopped reporting'])

    def test_ops_files_hold_no_account_identifiers(self):
        for path in sorted(OPS.rglob('*')):
            if path.is_file():
                with self.subTest(path=path.relative_to(OPS).as_posix()):
                    self.assertIsNone(ACCOUNT_MARKERS.search(path.read_text()))


if __name__ == '__main__':
    unittest.main()
