package pl.krktransit.schedule.adapter.outbound.postgres;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import pl.krktransit.schedule.application.querying.LookupFailure;
import pl.krktransit.schedule.application.querying.QueryCancellation;
import pl.krktransit.schedule.application.querying.ScheduleCatalog;
import pl.krktransit.schedule.application.querying.ScheduleVersionSummary;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.linepattern.LinePattern;
import pl.krktransit.schedule.domain.schedule.ProjectionState;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;

final class PostgresProjectionReader {
    private static final String REQUESTED_VERSION_SQL = "SELECT v.version_key, v.planner_format, EXISTS "
            + "(SELECT 1 FROM gtfs_schedule.schedule_days d WHERE d.version_key = v.version_key) AS has_days "
            + "FROM gtfs_schedule.feeds f LEFT JOIN gtfs_schedule.schedule_versions v "
            + "ON v.feed_key = f.feed_key AND v.zip_hash = ? AND v.deleting_at IS NULL "
            + "AND (v.superseded_at IS NULL OR v.superseded_at > ?) WHERE f.city_id = ? AND f.source_id = ?";
    private static final String FIND_ROUTE_SQL =
            "SELECT 1 FROM gtfs_schedule.routes WHERE version_key = ? AND route_id = ?";

    private final DataSource source;
    private final Clock clock;
    private final Duration retention;

    PostgresProjectionReader(DataSource source, Clock clock, Duration retention) {
        this.source = source;
        this.clock = clock;
        this.retention = retention;
    }

    List<ScheduleVersionSummary> availableVersions(QueryCancellation cancellation) {
        return read("read schedule versions", cancellation, connection ->
                new PostgresVersionListReader(new BatchedQuery(connection, cancellation), retention)
                        .read(retentionCutoff()));
    }

    ScheduleCatalog catalog(FeedId feed, ScheduleHash hash, QueryCancellation cancellation) {
        return read("read schedule catalog", cancellation, connection -> {
            long versionKey = readyVersion(connection, feed, hash);
            return new PostgresCatalogReader(new BatchedQuery(connection, cancellation), versionKey).read(hash);
        });
    }

    List<LinePattern> linePatterns(FeedId feed, ScheduleHash hash, String routeId, List<String> serviceIds,
                                   QueryCancellation cancellation) {
        return read("read line patterns", cancellation, connection -> {
            long versionKey = readyVersion(connection, feed, hash);
            requireRoute(connection, versionKey, routeId);
            return new PostgresLinePatternReader(new BatchedQuery(connection, cancellation), versionKey)
                    .read(routeId, serviceIds);
        });
    }

    private <T> T read(String operation, QueryCancellation cancellation, Read<T> action) {
        try (var transaction = PostgresTransaction.read(source);
             var running = new CancellableRead(transaction.connection(), cancellation)) {
            return action.from(transaction.connection());
        } catch (SQLException failure) {
            cancellation.check();
            throw PostgresFailures.translate(operation, failure);
        }
    }

    private Instant retentionCutoff() {
        return clock.instant().minus(retention);
    }

    private long readyVersion(Connection connection, FeedId feed, ScheduleHash hash) throws SQLException {
        try (var statement = connection.prepareStatement(REQUESTED_VERSION_SQL)) {
            statement.setString(1, hash.value());
            statement.setTimestamp(2, Timestamp.from(retentionCutoff()));
            statement.setString(3, feed.cityId());
            statement.setString(4, feed.sourceId());
            try (var result = statement.executeQuery()) {
                if (!result.next()) throw new LookupFailure(LookupFailure.Kind.UNKNOWN_FEED, "Unknown schedule source");
                Long versionKey = result.getObject("version_key", Long.class);
                if (versionKey == null) {
                    throw new LookupFailure(LookupFailure.Kind.VERSION_UNAVAILABLE,
                            "Requested schedule version is unavailable");
                }
                requireReady(ProjectionState.of(result.getInt("planner_format"), result.getBoolean("has_days")));
                return versionKey;
            }
        }
    }

    private static void requireReady(ProjectionState state) {
        switch (state) {
            case NOT_READY -> throw new LookupFailure(LookupFailure.Kind.PROJECTION_NOT_READY,
                    "Requested schedule version is not prepared yet");
            case NO_CALENDAR -> throw new LookupFailure(LookupFailure.Kind.CALENDAR_UNAVAILABLE,
                    "Requested schedule version has no usable calendar");
            case READY -> { }
        }
    }

    private static void requireRoute(Connection connection, long versionKey, String routeId) throws SQLException {
        try (var statement = connection.prepareStatement(FIND_ROUTE_SQL)) {
            statement.setLong(1, versionKey);
            statement.setString(2, routeId);
            try (var result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new LookupFailure(LookupFailure.Kind.ENTITY_NOT_FOUND,
                            "Line not found in requested schedule");
                }
            }
        }
    }

    private interface Read<T> {
        T from(Connection connection) throws SQLException;
    }
}
