from datetime import UTC, datetime, timedelta

from krktransit_prediction.adapter.background import ProjectionRefresher, describe_age, health_line
from krktransit_prediction.application.event_sync import SyncResult
from krktransit_prediction.application.ports import LineEventsUnavailable
from krktransit_prediction.application.prediction_stats import EmptyReason, PredictionStats, StatsSummary

START = datetime(2026, 12, 25, 12, 0, tzinfo=UTC)


class SteppingClock:
    def __init__(self) -> None:
        self.now = START

    def __call__(self) -> datetime:
        return self.now


class ReachableLines:
    def __init__(self, reachable: set[str]) -> None:
        self._reachable = reachable

    def refresh(self, line: str) -> SyncResult:
        if line not in self._reachable:
            raise LineEventsUnavailable(line)
        return SyncResult(line, 0, 0, False)


class IgnoredProjection:
    def expire(self, now: datetime) -> None:
        pass


def test_health_line_reports_minute_counts_reasons_and_ages() -> None:
    summary = StatsSummary(87939, 14, 1, {EmptyReason.NO_ANCHOR: 3, EmptyReason.UNSUPPORTED_HORIZON: 2}, 57.84)

    assert health_line(summary, 10) == (
        "event=prediction_health computed_1m=14 cache_hits_1m=1 events_fetched_1m=87939"
        " empty_out_of_scope_1m=0 empty_no_anchor_1m=3 empty_unknown_direction_1m=0"
        " empty_unsupported_horizon_1m=2 empty_failed_1m=0 mean_computation_ms=57.8 loop_age_s=10")


def test_health_line_leaves_out_an_unknown_mean_and_always_reports_the_loop_age() -> None:
    line = health_line(StatsSummary(0, 0, 0), 300)

    assert "mean_computation_ms" not in line
    assert line.endswith(" loop_age_s=300")


def test_lines_never_refreshed_count_from_the_start() -> None:
    clock = SteppingClock()
    refresher = ProjectionRefresher(ReachableLines({"52"}), IgnoredProjection(), frozenset({"52", "304"}),
                                    PredictionStats(), clock)
    clock.now = START + timedelta(minutes=1)
    refresher.refresh_all()

    assert refresher.stalest_refresh() == START
    assert refresher.oldest_success() is None


def test_summary_age_keeps_its_human_wording() -> None:
    assert describe_age(None) == "unknown (not every line read yet)"
    assert describe_age(12) == "12 s"
