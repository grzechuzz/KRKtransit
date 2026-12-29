package pl.krktransit.schedule.application.querying;

import java.time.Instant;
import java.util.List;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.schedule.CalendarIssue;
import pl.krktransit.schedule.domain.schedule.ProjectionState;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;

public record ScheduleVersionSummary(FeedId feed, ScheduleHash hash, Instant publishedAt, Instant availableUntil,
                                     int projectionFormat, ProjectionState state, List<ServiceDay> days,
                                     CalendarIssue calendarIssue) {
    public ScheduleVersionSummary { days = List.copyOf(days); }
}
