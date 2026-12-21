from __future__ import annotations

import math
from collections.abc import Mapping
from datetime import datetime, timedelta, timezone

from krktransit_prediction.domain.calendar import MINUTES_PER_DAY, WARSAW
from krktransit_prediction.domain.feature_row import FeatureValue

MOMENT_STEP_SECONDS = 30
POSITION_GRACE = timedelta(minutes=2)


def prediction_moment(now: datetime, position_time: datetime | None, anchor_time: datetime) -> datetime:
    latest = now if position_time is None else min(now, position_time + POSITION_GRACE)
    return max(step_start(latest), anchor_time)


def step_start(time: datetime) -> datetime:
    seconds = math.floor(time.timestamp() / MOMENT_STEP_SECONDS) * MOMENT_STEP_SECONDS
    return datetime.fromtimestamp(seconds, timezone.utc)


def time_values(anchor_values: Mapping[str, FeatureValue], anchor_time: datetime,
                moment: datetime) -> dict[str, FeatureValue]:
    elapsed = (moment - anchor_time).total_seconds()
    local = moment.astimezone(WARSAW)
    minute = local.hour * 60 + local.minute
    angle = 2 * math.pi * minute / MINUTES_PER_DAY
    return {
        "seconds_since_anchor": elapsed,
        "overdue_sec": elapsed - anchor_values["scheduled_travel_time_to_target_sec"],
        "elapsed_minus_hop_sec": elapsed - anchor_values["next_1_scheduled_travel_time_sec"],
        "now_minute_of_day": minute,
        "now_time_sin": math.sin(angle),
        "now_time_cos": math.cos(angle),
    }
