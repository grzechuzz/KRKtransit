from krktransit_prediction.adapter.background import describe_age, health_line
from krktransit_prediction.application.prediction_stats import EmptyReason, StatsSummary


def test_health_line_reports_minute_counts_reasons_and_ages() -> None:
    summary = StatsSummary(87939, 14, 1, {EmptyReason.NO_ANCHOR: 3, EmptyReason.UNSUPPORTED_HORIZON: 2}, 57.84)

    assert health_line(summary, 10) == (
        "event=prediction_health computed_1m=14 cache_hits_1m=1 events_fetched_1m=87939"
        " empty_out_of_scope_1m=0 empty_no_anchor_1m=3 empty_unknown_direction_1m=0"
        " empty_unsupported_horizon_1m=2 empty_failed_1m=0 mean_computation_ms=57.8 loop_age_s=10")


def test_health_line_leaves_out_values_that_are_not_known() -> None:
    line = health_line(StatsSummary(0, 0, 0), None)

    assert "mean_computation_ms" not in line
    assert "loop_age_s" not in line


def test_summary_age_keeps_its_human_wording() -> None:
    assert describe_age(None) == "unknown (not every line read yet)"
    assert describe_age(12) == "12 s"
