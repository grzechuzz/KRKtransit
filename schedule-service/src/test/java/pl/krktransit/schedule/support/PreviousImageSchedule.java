package pl.krktransit.schedule.support;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.postgresql.PGConnection;
import pl.krktransit.schedule.application.port.RowSource;
import pl.krktransit.schedule.application.port.ScheduleWriter;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.schedule.Route;
import pl.krktransit.schedule.domain.schedule.ScheduleCalendar;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;
import pl.krktransit.schedule.domain.schedule.ShapePoint;
import pl.krktransit.schedule.domain.schedule.Stop;
import pl.krktransit.schedule.domain.schedule.StopTime;
import pl.krktransit.schedule.domain.schedule.Trip;

public final class PreviousImageSchedule {
    private static final String ACQUIRE_WRITE_LOCK_SQL = "SELECT pg_advisory_xact_lock(?, ?)";
    private static final String REGISTER_FEED_SQL = "INSERT INTO gtfs_schedule.feeds (city_id, source_id) VALUES (?, ?) "
            + "ON CONFLICT (city_id, source_id) DO NOTHING";
    private static final String FIND_FEED_SQL = "SELECT feed_key, current_version_key FROM gtfs_schedule.feeds "
            + "WHERE city_id = ? AND source_id = ?";
    private static final String REUSABLE_VERSION_SQL = "SELECT version_key FROM gtfs_schedule.schedule_versions "
            + "WHERE feed_key = ? AND zip_hash = ? AND deleting_at IS NULL";
    private static final String CREATE_VERSION_SQL = "INSERT INTO gtfs_schedule.schedule_versions (feed_key, zip_hash, published_at) "
            + "VALUES (?, ?, ?) RETURNING version_key";
    private static final String SUPERSEDE_VERSION_SQL = "UPDATE gtfs_schedule.schedule_versions SET superseded_at = ? WHERE version_key = ?";
    private static final String PUBLISH_VERSION_SQL = "UPDATE gtfs_schedule.schedule_versions SET superseded_at = NULL, published_at = ? "
            + "WHERE version_key = ? AND deleting_at IS NULL";
    private static final String POINT_CURRENT_VERSION_SQL =
            "UPDATE gtfs_schedule.feeds SET current_version_key = ? WHERE feed_key = ?";

    private static final String COPY_ROUTES_SQL = "COPY gtfs_schedule.routes "
            + "(version_key, route_id, route_short_name) FROM STDIN WITH (FORMAT CSV)";
    private static final String COPY_STOPS_SQL = "COPY gtfs_schedule.stops "
            + "(version_key, stop_id, stop_name, stop_code, stop_desc, stop_lat, stop_lon) "
            + "FROM STDIN WITH (FORMAT CSV)";
    private static final String COPY_TRIPS_SQL = "COPY gtfs_schedule.trips "
            + "(version_key, trip_id, route_id, service_id, direction_id, headsign, shape_id) "
            + "FROM STDIN WITH (FORMAT CSV)";
    private static final String COPY_STOP_TIMES_SQL = "COPY gtfs_schedule.stop_times "
            + "(version_key, trip_id, stop_sequence, stop_id, arrival_seconds, departure_seconds) "
            + "FROM STDIN WITH (FORMAT CSV)";
    private static final String COPY_SHAPE_POINTS_SQL = "COPY gtfs_schedule.shape_points "
            + "(version_key, shape_id, shape_pt_lat, shape_pt_lon, shape_pt_sequence) "
            + "FROM STDIN WITH (FORMAT CSV)";

    private static final String OLDEST_EXPIRED_SQL = "SELECT v.version_key FROM gtfs_schedule.schedule_versions v "
            + "WHERE v.superseded_at <= ? AND NOT EXISTS "
            + "(SELECT 1 FROM gtfs_schedule.feeds f WHERE f.current_version_key = v.version_key) "
            + "ORDER BY v.deleting_at NULLS LAST, v.superseded_at, v.version_key LIMIT 1";
    private static final String MARK_DELETING_SQL = "UPDATE gtfs_schedule.schedule_versions SET deleting_at = ? "
            + "WHERE version_key = ? AND deleting_at IS NULL";
    private static final String DELETE_STOP_TIMES_SQL = "DELETE FROM gtfs_schedule.stop_times "
            + "WHERE ctid IN (SELECT ctid FROM gtfs_schedule.stop_times WHERE version_key = ? LIMIT ?)";
    private static final String DELETE_SHAPE_POINTS_SQL = "DELETE FROM gtfs_schedule.shape_points "
            + "WHERE ctid IN (SELECT ctid FROM gtfs_schedule.shape_points WHERE version_key = ? LIMIT ?)";
    private static final String DELETE_TRIPS_SQL = "DELETE FROM gtfs_schedule.trips "
            + "WHERE ctid IN (SELECT ctid FROM gtfs_schedule.trips WHERE version_key = ? LIMIT ?)";
    private static final String DELETE_STOPS_SQL = "DELETE FROM gtfs_schedule.stops "
            + "WHERE ctid IN (SELECT ctid FROM gtfs_schedule.stops WHERE version_key = ? LIMIT ?)";
    private static final String DELETE_ROUTES_SQL = "DELETE FROM gtfs_schedule.routes "
            + "WHERE ctid IN (SELECT ctid FROM gtfs_schedule.routes WHERE version_key = ? LIMIT ?)";
    private static final String DELETE_METADATA_SQL = "DELETE FROM gtfs_schedule.schedule_versions WHERE version_key = ?";
    private static final List<String> DELETE_CHILD_BATCH_SQL = List.of(
            DELETE_STOP_TIMES_SQL, DELETE_SHAPE_POINTS_SQL, DELETE_TRIPS_SQL, DELETE_STOPS_SQL, DELETE_ROUTES_SQL);

    private static final String PUBLISHED_FEEDS_SQL = """
            SELECT feed_key, current_version_key FROM gtfs_schedule.feeds
            WHERE current_version_key IS NOT NULL ORDER BY current_version_key
            """;
    private static final String LINE_VARIANTS_SQL = """
            WITH trip_patterns AS (
                SELECT t.trip_id, t.headsign, t.shape_id,
                    array_agg(st.stop_id ORDER BY st.stop_sequence) AS stop_ids
                FROM gtfs_schedule.routes r
                JOIN gtfs_schedule.trips t ON t.version_key = r.version_key AND t.route_id = r.route_id
                JOIN gtfs_schedule.stop_times st ON st.version_key = t.version_key AND st.trip_id = t.trip_id
                WHERE r.version_key = (SELECT current_version_key FROM gtfs_schedule.feeds WHERE feed_key = ?)
                    AND r.route_short_name = ?
                GROUP BY t.trip_id, t.headsign, t.shape_id
            ), variants AS (
                SELECT stop_ids, count(*) AS trips_count, min(shape_id) AS shape_id
                FROM trip_patterns GROUP BY stop_ids
            ), names AS (
                SELECT stop_ids, coalesce(headsign, '') AS headsign, count(*) AS headsign_count
                FROM trip_patterns GROUP BY stop_ids, coalesce(headsign, '')
            )
            SELECT v.*, n.headsign, n.headsign_count FROM variants v JOIN names n ON n.stop_ids = v.stop_ids
            ORDER BY v.stop_ids, n.headsign
            """;
    private static final String LINE_STOPS_SQL = """
            SELECT stop_id, stop_name, stop_desc, stop_lat, stop_lon FROM gtfs_schedule.stops
            WHERE version_key = ? AND stop_id = ANY (?)
            """;
    private static final String LINE_SHAPES_SQL = """
            SELECT shape_id, shape_pt_lat, shape_pt_lon FROM gtfs_schedule.shape_points
            WHERE version_key = ? AND shape_id = ANY (?)
            ORDER BY shape_id, shape_pt_sequence, point_key
            """;

    private static final Duration RETENTION = Duration.ofHours(24);

    private final DataSource source;
    private final RowEncoder encoder;

    public PreviousImageSchedule(DataSource source, RowEncoder encoder) {
        this.source = source;
        this.encoder = encoder;
    }

    @FunctionalInterface
    public interface RowEncoder {
        byte[] encode(Object... values);
    }

    public record Rows(Iterable<List<?>> routes, Iterable<List<?>> stops, Iterable<List<?>> trips,
                       Iterable<List<?>> stopTimes, Iterable<List<?>> shapePoints) {
        public static Rows from(Consumer<ScheduleWriter> load) {
            var collected = new CollectingWriter();
            load.accept(collected);
            return new Rows(collected.routes, collected.stops, collected.trips, collected.stopTimes,
                    collected.shapePoints);
        }
    }

    public static void createSchema(DataSource owner) {
        Flyway.configure()
                .defaultSchema("gtfs_schedule")
                .schemas("gtfs_schedule")
                .locations("classpath:db/schedule")
                .createSchemas(true)
                .cleanDisabled(true)
                .baselineOnMigrate(false)
                .target("2")
                .dataSource(owner)
                .load().migrate();
    }

    public long publish(FeedId feed, ScheduleHash hash, Rows rows, Instant now) throws SQLException {
        try (var connection = writeTransaction()) {
            update(connection, REGISTER_FEED_SQL, feed.cityId(), feed.sourceId());
            var registered = query(connection, FIND_FEED_SQL, feed.cityId(), feed.sourceId()).getFirst();
            var current = (Long) registered.getLast();
            var reusable = query(connection, REUSABLE_VERSION_SQL, registered.getFirst(), hash.value());
            long version = reusable.isEmpty() ? importVersion(connection, registered.getFirst(), hash, rows, now)
                    : (Long) reusable.getFirst().getFirst();
            if (current == null || current != version) {
                activate(connection, registered.getFirst(), current, version, now);
            }
            connection.commit();
            return version;
        }
    }

    private long importVersion(Connection connection, Object feedKey, ScheduleHash hash, Rows rows, Instant now)
            throws SQLException {
        long version = (Long) query(connection, CREATE_VERSION_SQL, feedKey, hash.value(), Timestamp.from(now))
                .getFirst().getFirst();
        copy(connection, COPY_ROUTES_SQL, version, rows.routes());
        copy(connection, COPY_STOPS_SQL, version, rows.stops());
        copy(connection, COPY_TRIPS_SQL, version, rows.trips());
        copy(connection, COPY_STOP_TIMES_SQL, version, rows.stopTimes());
        copy(connection, COPY_SHAPE_POINTS_SQL, version, rows.shapePoints());
        return version;
    }

    private static void activate(Connection connection, Object feedKey, Long current, long version, Instant now)
            throws SQLException {
        if (current != null) {
            update(connection, SUPERSEDE_VERSION_SQL, Timestamp.from(now), current);
        }
        if (update(connection, PUBLISH_VERSION_SQL, Timestamp.from(now), version) != 1) {
            throw new IllegalStateException("Cannot publish a version undergoing cleanup");
        }
        update(connection, POINT_CURRENT_VERSION_SQL, version, feedKey);
    }

    private void copy(Connection connection, String sql, long version, Iterable<List<?>> rows) throws SQLException {
        var copy = connection.unwrap(PGConnection.class).getCopyAPI().copyIn(sql);
        try {
            for (var row : rows) {
                var values = new ArrayList<Object>(row);
                values.addFirst(version);
                var bytes = encoder.encode(values.toArray());
                copy.writeToCopy(bytes, 0, bytes.length);
            }
            copy.endCopy();
        } finally {
            if (copy.isActive()) {
                copy.cancelCopy();
            }
        }
    }

    public long purgeExpired(int batchSize, Instant now) throws SQLException {
        long total = 0;
        long removed;
        do {
            removed = purgeBatch(batchSize, now);
            total += removed;
        } while (removed > 0);
        return total;
    }

    private long purgeBatch(int batchSize, Instant now) throws SQLException {
        try (var connection = writeTransaction()) {
            var expired = query(connection, OLDEST_EXPIRED_SQL, Timestamp.from(now.minus(RETENTION)));
            long removed = 0;
            if (!expired.isEmpty()) {
                var version = expired.getFirst().getFirst();
                update(connection, MARK_DELETING_SQL, Timestamp.from(now), version);
                removed = deleteOwnedBatch(connection, version, batchSize);
            }
            connection.commit();
            return removed;
        }
    }

    private static long deleteOwnedBatch(Connection connection, Object version, int batchSize) throws SQLException {
        for (String sql : DELETE_CHILD_BATCH_SQL) {
            long removed = update(connection, sql, version, batchSize);
            if (removed > 0) {
                return removed;
            }
        }
        return update(connection, DELETE_METADATA_SQL, version);
    }

    public List<List<Object>> readLine(String line, Runnable beforeEnd) throws SQLException {
        try (var connection = source.getConnection()) {
            connection.setReadOnly(true);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setAutoCommit(false);
            var result = new ArrayList<List<Object>>();
            for (var feed : query(connection, PUBLISHED_FEEDS_SQL)) {
                result.addAll(readFeedLine(connection, feed.getFirst(), feed.getLast(), line));
            }
            beforeEnd.run();
            connection.rollback();
            return result;
        }
    }

    private static List<List<Object>> readFeedLine(Connection connection, Object feedKey, Object version, String line)
            throws SQLException {
        var result = new ArrayList<>(query(connection, LINE_VARIANTS_SQL, feedKey, line));
        var stops = new LinkedHashSet<Object>();
        var shapes = new LinkedHashSet<Object>();
        for (var variant : result) {
            stops.addAll((List<?>) variant.getFirst());
            shapes.add(variant.get(2));
        }
        result.addAll(query(connection, LINE_STOPS_SQL, version, textArray(connection, stops)));
        result.addAll(query(connection, LINE_SHAPES_SQL, version, textArray(connection, shapes)));
        return result;
    }

    private static Array textArray(Connection connection, Set<Object> values) throws SQLException {
        return connection.createArrayOf("text", values.toArray());
    }

    private Connection writeTransaction() throws SQLException {
        var connection = source.getConnection();
        connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        connection.setAutoCommit(false);
        query(connection, ACQUIRE_WRITE_LOCK_SQL, 0x4b524b54, 0x53434844);
        return connection;
    }

    private static int update(Connection connection, String sql, Object... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            bind(statement, values);
            return statement.executeUpdate();
        }
    }

    private static List<List<Object>> query(Connection connection, String sql, Object... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            bind(statement, values);
            try (var result = statement.executeQuery()) {
                var rows = new ArrayList<List<Object>>();
                while (result.next()) {
                    rows.add(row(result));
                }
                return rows;
            }
        }
    }

    private static void bind(PreparedStatement statement, Object... values) throws SQLException {
        for (int index = 0; index < values.length; index++) {
            statement.setObject(index + 1, values[index]);
        }
    }

    private static List<Object> row(ResultSet result) throws SQLException {
        var values = new ArrayList<Object>();
        for (int column = 1; column <= result.getMetaData().getColumnCount(); column++) {
            var value = result.getObject(column);
            values.add(value instanceof Array array ? List.of((Object[]) array.getArray()) : value);
        }
        return Collections.unmodifiableList(values);
    }

    private static final class CollectingWriter implements ScheduleWriter {
        private final List<List<?>> routes = new ArrayList<>();
        private final List<List<?>> stops = new ArrayList<>();
        private final List<List<?>> trips = new ArrayList<>();
        private final List<List<?>> stopTimes = new ArrayList<>();
        private final List<List<?>> shapePoints = new ArrayList<>();

        @Override
        public void writeRoutes(RowSource<Route> rows) {
            rows.forEach(row -> routes.add(Arrays.asList(row.id(), row.lineNumber())));
        }

        @Override
        public void writeStops(RowSource<Stop> rows) {
            rows.forEach(row -> stops.add(Arrays.asList(row.id(), row.name(), row.code(), row.description(),
                    row.latitude(), row.longitude())));
        }

        @Override
        public void writeTrips(RowSource<Trip> rows) {
            rows.forEach(row -> trips.add(Arrays.asList(row.id(), row.routeId(), row.serviceId(), row.directionId(),
                    row.headsign(), row.shapeId())));
        }

        @Override
        public void writeStopTimes(RowSource<StopTime> rows) {
            rows.forEach(row -> stopTimes.add(Arrays.asList(row.tripId(), row.sequence(), row.stopId(),
                    row.arrivalSeconds(), row.departureSeconds())));
        }

        @Override
        public void writeShapePoints(RowSource<ShapePoint> rows) {
            rows.forEach(row -> shapePoints.add(Arrays.asList(row.shapeId(), row.latitude(), row.longitude(),
                    row.sequence())));
        }

        @Override
        public void writeCalendar(ScheduleCalendar calendar) {}
    }
}
