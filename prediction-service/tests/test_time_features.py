import math
from datetime import datetime, timedelta, timezone

from krktransit_prediction.domain.feature_row import TIME_FEATURE_NAMES
from krktransit_prediction.domain.time_features import prediction_moment, time_values

ANCHOR = datetime(2026, 12, 21, 16, 26, 20, tzinfo=timezone.utc)


def after(seconds: float) -> datetime:
    return ANCHOR + timedelta(seconds=seconds)


def test_the_moment_is_aligned_to_the_clock_and_never_precedes_the_anchor():
    assert prediction_moment(after(75), None, ANCHOR) == after(70)
    assert prediction_moment(after(5), None, ANCHOR) == ANCHOR


def test_the_moment_stops_two_minutes_after_the_last_position():
    assert prediction_moment(after(600), after(590), ANCHOR) == after(580)
    assert prediction_moment(after(600), after(100), ANCHOR) == after(220)
    assert prediction_moment(after(600), after(-300), ANCHOR) == ANCHOR


def test_time_values_compare_the_elapsed_time_with_the_schedule():
    row = {"scheduled_travel_time_to_target_sec": 480, "next_1_scheduled_travel_time_sec": 120.0}
    values = time_values(row, ANCHOR, after(580))
    assert tuple(values) == TIME_FEATURE_NAMES
    assert (values["seconds_since_anchor"], values["overdue_sec"], values["elapsed_minus_hop_sec"]) == (580, 100, 460)
    assert values["now_minute_of_day"] == 17 * 60 + 36
    assert values["now_time_sin"] == math.sin(2 * math.pi * 1056 / 1440)
    assert values["now_time_cos"] == math.cos(2 * math.pi * 1056 / 1440)


def test_a_missing_next_segment_stays_missing():
    row = {"scheduled_travel_time_to_target_sec": 60, "next_1_scheduled_travel_time_sec": math.nan}
    assert math.isnan(time_values(row, ANCHOR, after(30))["elapsed_minus_hop_sec"])
