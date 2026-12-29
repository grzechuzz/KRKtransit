package pl.krktransit.schedule.adapter.outbound.postgres;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import pl.krktransit.schedule.application.querying.ResponseBudget;
import pl.krktransit.schedule.application.querying.ScheduleVersionSummary;
import pl.krktransit.schedule.application.querying.ServiceDay;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.schedule.CalendarIssue;
import pl.krktransit.schedule.domain.schedule.ProjectionState;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;

final class PostgresVersionListReader {
    private static final String AVAILABLE_VERSIONS_SQL = "SELECT v.version_key, f.city_id, f.source_id, v.zip_hash, "
            + "v.published_at, v.superseded_at, v.planner_format, v.calendar_issue, d.service_date, d.trips_count "
            + "FROM gtfs_schedule.schedule_versions v JOIN gtfs_schedule.feeds f ON f.feed_key = v.feed_key "
            + "LEFT JOIN gtfs_schedule.schedule_days d ON d.version_key = v.version_key AND v.planner_format = ? "
            + "WHERE v.deleting_at IS NULL AND (v.superseded_at IS NULL OR v.superseded_at > ?) "
            + "ORDER BY f.city_id COLLATE \"C\", f.source_id COLLATE \"C\", v.superseded_at DESC NULLS FIRST, "
            + "v.version_key DESC, d.service_date";

    private final Connection connection;
    private final Duration retention;
    private final ResponseBudget budget = new ResponseBudget();
    private final Map<Long, ListedVersion> versions = new LinkedHashMap<>();

    PostgresVersionListReader(Connection connection, Duration retention) {
        this.connection = connection;
        this.retention = retention;
    }

    List<ScheduleVersionSummary> read(Instant retentionCutoff) throws SQLException {
        BatchedQuery.forEach(connection, AVAILABLE_VERSIONS_SQL, statement -> {
            statement.setInt(1, ProjectionState.CURRENT_FORMAT);
            statement.setTimestamp(2, Timestamp.from(retentionCutoff));
        }, this::addRow);
        return versions.values().stream().map(version -> version.summary(retention)).toList();
    }

    private void addRow(ResultSet rows) throws SQLException {
        long versionKey = rows.getLong("version_key");
        var version = versions.get(versionKey);
        if (version == null) {
            version = listedVersion(rows);
            versions.put(versionKey, version);
        }
        var date = rows.getObject("service_date", LocalDate.class);
        if (date != null) version.days().add(serviceDay(date, rows.getInt("trips_count")));
    }

    private ListedVersion listedVersion(ResultSet rows) throws SQLException {
        var feed = new FeedId(rows.getString("city_id"), rows.getString("source_id"));
        var hash = new ScheduleHash(rows.getString("zip_hash"));
        budget.addText(feed.cityId());
        budget.addText(feed.sourceId());
        budget.addText(hash.value());
        return new ListedVersion(feed, hash, rows.getTimestamp("published_at").toInstant(),
                rows.getTimestamp("superseded_at"), rows.getInt("planner_format"), rows.getString("calendar_issue"),
                new ArrayList<>());
    }

    private ServiceDay serviceDay(LocalDate date, int tripsCount) {
        budget.addDate(date);
        budget.addNumber(tripsCount);
        return new ServiceDay(date, tripsCount);
    }

    private record ListedVersion(FeedId feed, ScheduleHash hash, Instant publishedAt, Timestamp supersededAt,
                                 int plannerFormat, String calendarIssue, List<ServiceDay> days) {
        private ScheduleVersionSummary summary(Duration retention) {
            var state = ProjectionState.of(plannerFormat, !days.isEmpty());
            return new ScheduleVersionSummary(feed, hash, publishedAt, availableUntil(retention), plannerFormat,
                    state, days, issue(state));
        }

        private Instant availableUntil(Duration retention) {
            return supersededAt == null ? null : supersededAt.toInstant().plus(retention);
        }

        private CalendarIssue issue(ProjectionState state) {
            return state == ProjectionState.NO_CALENDAR && calendarIssue != null
                    ? CalendarIssue.valueOf(calendarIssue) : null;
        }
    }
}
