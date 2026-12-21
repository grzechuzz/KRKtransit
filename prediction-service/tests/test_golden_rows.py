import csv
import gzip
import json
import shutil
from datetime import datetime, timedelta
from pathlib import Path

import numpy as np
import pytest

from krktransit_prediction.adapter.bundle import BundleError, load_bundle
from krktransit_prediction.domain.calendar import WARSAW
from krktransit_prediction.domain.feature_row import FEATURE_NAMES, TIME_FEATURE_NAMES
from krktransit_prediction.domain.time_features import time_values

BUNDLE = Path(__file__).resolve().parents[1] / "bundle"
CATEGORICAL = frozenset(json.loads((BUNDLE / "manifest.json").read_text())["categorical_features"])


@pytest.fixture(scope="module")
def bundle():
    return load_bundle(BUNDLE)


def golden_rows():
    with gzip.open(BUNDLE / "golden_rows.csv.gz", "rt", encoding="utf-8", newline="") as handle:
        return list(csv.DictReader(handle))


def feature_value(name: str, text: str):
    if text == "":
        return None
    return text if name in CATEGORICAL else float(text)


def test_the_committed_bundle_reproduces_every_golden_row_exactly(bundle):
    rows = golden_rows()
    gains = bundle.model.predict_gains([{name: feature_value(name, row[name]) for name in FEATURE_NAMES}
                                        for row in rows])
    assert len(rows) == 2000
    assert gains == [float(row["expected_gain_sec"]) for row in rows]


def test_time_features_match_the_training_code():
    for row in golden_rows():
        moment = datetime(2026, 12, 21, tzinfo=WARSAW) + timedelta(minutes=int(float(row["now_minute_of_day"])))
        anchor_time = moment - timedelta(seconds=float(row["seconds_since_anchor"]))
        anchor_values = {name: float(row[name] or "nan") for name in
                         ("scheduled_travel_time_to_target_sec", "next_1_scheduled_travel_time_sec")}
        served = time_values(anchor_values, anchor_time, moment)
        expected = [float(row[name] or "nan") for name in TIME_FEATURE_NAMES]
        assert np.array_equal(np.float32(list(served.values())), np.float32(expected), equal_nan=True), row["row_id"]


def test_single_rows_and_unknown_categories_are_encoded_like_training(bundle):
    row = {name: feature_value(name, golden_rows()[0][name]) for name in FEATURE_NAMES}
    assert bundle.model.predict_gains([row]) == [float(golden_rows()[0]["expected_gain_sec"])]
    encoded = bundle.model.encode([{**row, "current_stop_key": "never seen|99", "prev_5_stop_key": None}])
    assert encoded[0, FEATURE_NAMES.index("current_stop_key")] == 1
    assert encoded[0, FEATURE_NAMES.index("prev_5_stop_key")] == 0


def test_the_bundle_exposes_its_scope_and_context(bundle):
    assert bundle.version == "lightgbm-e2-20261122"
    assert bundle.line_scope == frozenset({"139", "163", "179", "304", "578"})
    assert bundle.context.horizons == (1, 2, 3, 4, 5)
    assert bundle.context.history_lag_seconds == 30
    assert len(bundle.context.profile) == 93737


def test_a_tampered_bundle_is_rejected(tmp_path):
    copy = tmp_path / "bundle"
    shutil.copytree(BUNDLE, copy)
    with (copy / "holidays.json").open("a") as handle:
        handle.write(" ")
    with pytest.raises(BundleError, match="Checksum differs for holidays.json"):
        load_bundle(copy)
    with pytest.raises(BundleError):
        load_bundle(tmp_path / "missing")
