package pl.krktransit.schedule.adapter.outbound.postgres;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import pl.krktransit.schedule.application.importing.OutdatedVersion;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.schedule.CalendarIssue;
import pl.krktransit.schedule.domain.schedule.ProjectionState;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;

final class PostgresVersions {
    private static final String REGISTER_FEED_SQL = "INSERT INTO gtfs_schedule.feeds (city_id, source_id) VALUES (?, ?) "
            + "ON CONFLICT (city_id, source_id) DO NOTHING";
    private static final String FIND_FEED_SQL = "SELECT feed_key, current_version_key FROM gtfs_schedule.feeds "
            + "WHERE city_id = ? AND source_id = ?";
    private static final String UP_TO_DATE_VERSION_SQL = "SELECT 1 FROM gtfs_schedule.feeds f "
            + "JOIN gtfs_schedule.schedule_versions v ON v.version_key = f.current_version_key "
            + "WHERE f.city_id = ? AND f.source_id = ? AND v.zip_hash = ? AND v.planner_format = ?";
    private static final String REUSABLE_VERSION_SQL = "SELECT version_key, planner_format, published_at, superseded_at "
            + "FROM gtfs_schedule.schedule_versions "
            + "WHERE feed_key = ? AND zip_hash = ? AND deleting_at IS NULL";
    private static final String OUTDATED_VERSIONS_SQL = "SELECT f.city_id, f.source_id, v.zip_hash "
            + "FROM gtfs_schedule.schedule_versions v JOIN gtfs_schedule.feeds f ON f.feed_key = v.feed_key "
            + "WHERE v.planner_format <> ? AND v.deleting_at IS NULL "
            + "AND (v.superseded_at IS NULL OR v.superseded_at > ?) "
            + "ORDER BY v.superseded_at DESC NULLS FIRST, f.city_id, f.source_id";
    private static final String CREATE_VERSION_SQL = "INSERT INTO gtfs_schedule.schedule_versions "
            + "(feed_key, zip_hash, published_at, superseded_at) VALUES (?, ?, ?, ?) RETURNING version_key";
    private static final String COMPLETE_PROJECTION_SQL = "UPDATE gtfs_schedule.schedule_versions "
            + "SET planner_format = ?, calendar_issue = ? WHERE version_key = ?";
    private static final String RETIRE_VERSION_SQL = "UPDATE gtfs_schedule.schedule_versions "
            + "SET deleting_at = ?, superseded_at = coalesce(superseded_at, ?) WHERE version_key = ?";
    private static final String SUPERSEDE_VERSION_SQL = "UPDATE gtfs_schedule.schedule_versions SET superseded_at = ? WHERE version_key = ?";
    private static final String PUBLISH_VERSION_SQL = "UPDATE gtfs_schedule.schedule_versions SET superseded_at = NULL, published_at = ? "
            + "WHERE version_key = ? AND deleting_at IS NULL";

    private static final String POINT_CURRENT_VERSION_SQL =
            "UPDATE gtfs_schedule.feeds SET current_version_key = ? WHERE feed_key = ?";

    record FeedVersion(long feedKey, Long currentVersionKey) {
        boolean isCurrent(StoredVersion version) {
            return Long.valueOf(version.versionKey()).equals(currentVersionKey);
        }
    }

    record StoredVersion(long versionKey, int plannerFormat, Instant publishedAt, Instant supersededAt) {
        boolean hasCurrentFormat() {
            return plannerFormat == ProjectionState.CURRENT_FORMAT;
        }

        boolean needsRebuild(Instant retentionCutoff) {
            return !hasCurrentFormat() && (supersededAt == null || supersededAt.isAfter(retentionCutoff));
        }
    }

    private PostgresVersions() {}

    static void register(Connection connection, FeedId feed) throws SQLException {
        try (var statement = connection.prepareStatement(REGISTER_FEED_SQL)) {
            statement.setString(1, feed.cityId());
            statement.setString(2, feed.sourceId());
            statement.executeUpdate();
        }
    }

    static FeedVersion feed(Connection connection, FeedId feed) throws SQLException {
        try (var statement = connection.prepareStatement(FIND_FEED_SQL)) {
            statement.setString(1, feed.cityId());
            statement.setString(2, feed.sourceId());
            try (var result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new IllegalStateException("Schedule source has not been registered");
                }
                return new FeedVersion(result.getLong(1), result.getObject(2, Long.class));
            }
        }
    }

    static boolean isUpToDate(Connection connection, FeedId feed, ScheduleHash hash) throws SQLException {
        try (var statement = connection.prepareStatement(UP_TO_DATE_VERSION_SQL)) {
            statement.setString(1, feed.cityId());
            statement.setString(2, feed.sourceId());
            statement.setString(3, hash.value());
            statement.setInt(4, ProjectionState.CURRENT_FORMAT);
            try (var result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    static Optional<StoredVersion> reusable(Connection connection, long feedKey, ScheduleHash hash)
            throws SQLException {
        try (var statement = connection.prepareStatement(REUSABLE_VERSION_SQL)) {
            statement.setLong(1, feedKey);
            statement.setString(2, hash.value());
            try (var result = statement.executeQuery()) {
                return result.next() ? Optional.of(storedVersion(result)) : Optional.empty();
            }
        }
    }

    private static StoredVersion storedVersion(ResultSet result) throws SQLException {
        Timestamp supersededAt = result.getTimestamp("superseded_at");
        return new StoredVersion(result.getLong("version_key"), result.getInt("planner_format"),
                result.getTimestamp("published_at").toInstant(),
                supersededAt == null ? null : supersededAt.toInstant());
    }

    static List<OutdatedVersion> outdated(Connection connection, Instant retentionCutoff) throws SQLException {
        var versions = new ArrayList<OutdatedVersion>();
        try (var statement = connection.prepareStatement(OUTDATED_VERSIONS_SQL)) {
            statement.setInt(1, ProjectionState.CURRENT_FORMAT);
            statement.setTimestamp(2, Timestamp.from(retentionCutoff));
            try (var result = statement.executeQuery()) {
                while (result.next()) {
                    versions.add(new OutdatedVersion(new FeedId(result.getString("city_id"),
                            result.getString("source_id")), new ScheduleHash(result.getString("zip_hash"))));
                }
            }
        }
        return List.copyOf(versions);
    }

    static long create(Connection connection, long feedKey, ScheduleHash hash, Instant publishedAt,
                       Instant supersededAt) throws SQLException {
        try (var statement = connection.prepareStatement(CREATE_VERSION_SQL)) {
            statement.setLong(1, feedKey);
            statement.setString(2, hash.value());
            statement.setTimestamp(3, Timestamp.from(publishedAt));
            statement.setTimestamp(4, supersededAt == null ? null : Timestamp.from(supersededAt));
            try (var result = statement.executeQuery()) {
                result.next();
                return result.getLong(1);
            }
        }
    }

    static void completeProjection(Connection connection, long versionKey, CalendarIssue issue) throws SQLException {
        try (var statement = connection.prepareStatement(COMPLETE_PROJECTION_SQL)) {
            statement.setInt(1, ProjectionState.CURRENT_FORMAT);
            statement.setString(2, issue == null ? null : issue.name());
            statement.setLong(3, versionKey);
            statement.executeUpdate();
        }
    }

    static void retire(Connection connection, long versionKey, Instant now) throws SQLException {
        try (var statement = connection.prepareStatement(RETIRE_VERSION_SQL)) {
            statement.setTimestamp(1, Timestamp.from(now));
            statement.setTimestamp(2, Timestamp.from(now));
            statement.setLong(3, versionKey);
            statement.executeUpdate();
        }
    }

    static void activate(Connection connection, FeedVersion feed, long versionKey, Instant now)
            throws SQLException {
        if (feed.currentVersionKey() != null) {
            supersede(connection, feed.currentVersionKey(), now);
        }
        publish(connection, versionKey, now);
        pointCurrent(connection, feed.feedKey(), versionKey);
    }

    private static void supersede(Connection connection, long versionKey, Instant now) throws SQLException {
        try (var statement = connection.prepareStatement(SUPERSEDE_VERSION_SQL)) {
            statement.setTimestamp(1, Timestamp.from(now));
            statement.setLong(2, versionKey);
            statement.executeUpdate();
        }
    }

    private static void publish(Connection connection, long versionKey, Instant now) throws SQLException {
        try (var statement = connection.prepareStatement(PUBLISH_VERSION_SQL)) {
            statement.setTimestamp(1, Timestamp.from(now));
            statement.setLong(2, versionKey);
            if (statement.executeUpdate() != 1) {
                throw new IllegalStateException("Cannot publish a version undergoing cleanup");
            }
        }
    }

    static void pointCurrent(Connection connection, long feedKey, long versionKey) throws SQLException {
        try (var statement = connection.prepareStatement(POINT_CURRENT_VERSION_SQL)) {
            statement.setLong(1, versionKey);
            statement.setLong(2, feedKey);
            statement.executeUpdate();
        }
    }
}
