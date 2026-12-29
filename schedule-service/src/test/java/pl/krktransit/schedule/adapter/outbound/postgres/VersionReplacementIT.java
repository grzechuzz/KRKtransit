package pl.krktransit.schedule.adapter.outbound.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.schedule.domain.schedule.BoardingType.REGULAR;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import pl.krktransit.schedule.application.importing.OutdatedVersion;
import pl.krktransit.schedule.application.importing.PublicationOutcome;
import pl.krktransit.schedule.application.port.ScheduleWriter;
import pl.krktransit.schedule.application.querying.TripStop;
import pl.krktransit.schedule.bootstrap.MigrationCommand;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.schedule.CalendarIssue;
import pl.krktransit.schedule.domain.schedule.Route;
import pl.krktransit.schedule.domain.schedule.ScheduleCalendar;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;
import pl.krktransit.schedule.domain.schedule.ShapePoint;
import pl.krktransit.schedule.domain.schedule.Stop;
import pl.krktransit.schedule.domain.schedule.StopTime;
import pl.krktransit.schedule.domain.schedule.Trip;
import pl.krktransit.schedule.support.ObservedDataSource;
import pl.krktransit.schedule.support.SchedulePostgresContainer;

@Testcontainers
@Timeout(60)
class VersionReplacementIT {
    private static final String OUTDATE_VERSION_SQL = "UPDATE gtfs_schedule.schedule_versions v "
            + "SET planner_format = 0, calendar_issue = NULL FROM gtfs_schedule.feeds f "
            + "WHERE f.feed_key = v.feed_key AND f.source_id = ?";
    private static final String VERSION_KEYS_SQL = "SELECT v.version_key FROM gtfs_schedule.schedule_versions v "
            + "JOIN gtfs_schedule.feeds f ON f.feed_key = v.feed_key WHERE f.source_id = ? ORDER BY v.version_key";
    private static final String CURRENT_KEY_SQL =
            "SELECT current_version_key FROM gtfs_schedule.feeds WHERE source_id = ?";
    private static final String WAITING_FOR_WRITE_LOCK_SQL = "SELECT 1 FROM pg_locks "
            + "WHERE locktype = 'advisory' AND classid = ? AND objid = ? AND NOT granted";

    @Container
    private static final SchedulePostgresContainer POSTGRES = new SchedulePostgresContainer();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-17T12:00:00Z"), ZoneOffset.UTC);
    private static final ScheduleHash HASH = new ScheduleHash("a".repeat(64));
    private static final int OLD_START = 36_000;
    private static final int NEW_START = 37_000;
    private static final List<Integer> OLD_ARRIVALS = List.of(OLD_START, OLD_START + 60);
    private static final List<Integer> NEW_ARRIVALS = List.of(NEW_START, NEW_START + 60);
    private static DataSource source;

    @BeforeAll
    static void migrateOwnedDatabase() {
        source = POSTGRES.dataSource();
        MigrationCommand.migrate(source);
    }

    @Test
    void readStartedBeforeTheSwapFinishesOnOldRows() throws Exception {
        FeedId feed = publishedInOldFormat();
        var tripSource = ObservedDataSource.pausingBeforeStatement(source, 2);
        var lineSource = ObservedDataSource.pausingBeforeStatement(source, 2);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var trip = executor.submit(() -> arrivals(new PostgresScheduleReader(tripSource, CLOCK), feed));
            var line = executor.submit(() -> headsigns(new PostgresScheduleReader(lineSource, CLOCK), feed));
            try {
                assertThat(tripSource.awaitPause()).isTrue();
                assertThat(lineSource.awaitPause()).isTrue();
                assertThat(new PostgresSchedulePublication(source, CLOCK).rebuild(new OutdatedVersion(feed, HASH),
                        writer -> load(writer, feed, NEW_START))).isEqualTo(PublicationOutcome.REBUILT);
            } finally {
                tripSource.release();
                lineSource.release();
            }
            assertThat(trip.get(20, TimeUnit.SECONDS)).isEqualTo(OLD_ARRIVALS);
            assertThat(line.get(20, TimeUnit.SECONDS)).containsExactly(headsign(OLD_START));
        }

        var reader = new PostgresScheduleReader(source, CLOCK);
        assertThat(arrivals(reader, feed)).isEqualTo(NEW_ARRIVALS);
        assertThat(headsigns(reader, feed)).containsExactly(headsign(NEW_START));
    }

    @Test
    void readsBeforeCommitSeeOldAndAfterCommitSeeNewRows() throws Exception {
        FeedId feed = publishedInOldFormat();
        var reader = new PostgresScheduleReader(source, CLOCK);
        var loaded = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var firstRead = new CountDownLatch(1);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var replacement = executor.submit(() -> new PostgresSchedulePublication(source, CLOCK).publish(feed, HASH,
                    writer -> loadAndWait(writer, feed, loaded, release)));
            Future<Set<List<Integer>>> observed;
            try {
                assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(reader.currentHash(feed)).isEqualTo(HASH);
                assertThat(arrivals(reader, feed)).isEqualTo(OLD_ARRIVALS);
                assertThat(headsigns(reader, feed)).containsExactly(headsign(OLD_START));
                observed = executor.submit(() -> arrivalsUntilReplaced(reader, feed, firstRead));
                assertThat(firstRead.await(10, TimeUnit.SECONDS)).isTrue();
            } finally {
                release.countDown();
            }
            assertThat(replacement.get(20, TimeUnit.SECONDS)).isEqualTo(PublicationOutcome.REBUILT);
            assertThat(observed.get(20, TimeUnit.SECONDS)).containsExactly(OLD_ARRIVALS, NEW_ARRIVALS);
        }

        assertThat(reader.currentHash(feed)).isEqualTo(HASH);
        assertThat(arrivals(reader, feed)).isEqualTo(NEW_ARRIVALS);
        assertThat(headsigns(reader, feed)).containsExactly(headsign(NEW_START));
    }

    @Test
    void cleanupWaitsForReplacementAndRemovesOnlyTheOldRow() throws Exception {
        FeedId feed = publishedInOldFormat();
        long oldVersion = keys(VERSION_KEYS_SQL, feed).getFirst();
        var tomorrow = Clock.offset(CLOCK, Duration.ofHours(24));
        var loaded = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var replacement = executor.submit(() -> new PostgresSchedulePublication(source, CLOCK)
                    .rebuild(new OutdatedVersion(feed, HASH), writer -> loadAndWait(writer, feed, loaded, release)));
            Future<Long> cleanup;
            try {
                assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
                cleanup = executor.submit(() -> new PostgresSchedulePublication(source, tomorrow).purgeExpired(100));
                awaitWaitingForWriteLock();
                assertThat(cleanup).isNotDone();
            } finally {
                release.countDown();
            }
            assertThat(replacement.get(20, TimeUnit.SECONDS)).isEqualTo(PublicationOutcome.REBUILT);
            assertThat(cleanup.get(20, TimeUnit.SECONDS)).isPositive();
        }

        assertThat(keys(VERSION_KEYS_SQL, feed)).doesNotContain(oldVersion).hasSize(1)
                .isEqualTo(keys(CURRENT_KEY_SQL, feed));
        assertThat(arrivals(new PostgresScheduleReader(source, tomorrow), feed)).isEqualTo(NEW_ARRIVALS);
    }

    private static FeedId publishedInOldFormat() throws SQLException {
        FeedId feed = new FeedId("testcity", "pg" + UUID.randomUUID().toString().replace("-", ""));
        new PostgresSchedulePublication(source, CLOCK).publish(feed, HASH, writer -> load(writer, feed, OLD_START));
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(OUTDATE_VERSION_SQL)) {
            statement.setString(1, feed.sourceId());
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
        return feed;
    }

    private static Set<List<Integer>> arrivalsUntilReplaced(PostgresScheduleReader reader, FeedId feed,
                                                            CountDownLatch firstRead) {
        var observed = new LinkedHashSet<List<Integer>>();
        while (!observed.contains(NEW_ARRIVALS) && !Thread.currentThread().isInterrupted()) {
            observed.add(arrivals(reader, feed));
            firstRead.countDown();
        }
        return observed;
    }

    private static List<Integer> arrivals(PostgresScheduleReader reader, FeedId feed) {
        return reader.tripContext(HASH, feed.scope("trip")).stops().stream().map(TripStop::arrivalSeconds).toList();
    }

    private static Set<String> headsigns(PostgresScheduleReader reader, FeedId feed) {
        var headsigns = new LinkedHashSet<String>();
        reader.lineRouteVariants(line(feed)).forEach(variant -> headsigns.addAll(variant.headsignCounts().keySet()));
        return headsigns;
    }

    private static String line(FeedId feed) {
        return "L" + feed.sourceId();
    }

    private static String headsign(int start) {
        return "Departure " + start;
    }

    private static void loadAndWait(ScheduleWriter writer, FeedId feed, CountDownLatch loaded, CountDownLatch release) {
        load(writer, feed, NEW_START);
        loaded.countDown();
        try {
            if (!release.await(20, TimeUnit.SECONDS)) {
                throw new AssertionError("Test did not release the blocked replacement");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Test replacement interrupted", interrupted);
        }
    }

    private static void load(ScheduleWriter writer, FeedId feed, int start) {
        writer.writeRoutes(receiver -> receiver.accept(new Route(feed.scope("route"), line(feed), 3)));
        writer.writeStops(receiver -> {
            receiver.accept(new Stop(feed.scope("a"), "A", null, null, 50.0, 19.0));
            receiver.accept(new Stop(feed.scope("b"), "B", null, null, 50.1, 19.1));
        });
        writer.writeTrips(receiver -> receiver.accept(new Trip(feed.scope("trip"), feed.scope("route"), "service", 0,
                headsign(start), feed.scope("shape"))));
        writer.writeStopTimes(receiver -> {
            receiver.accept(new StopTime(feed.scope("trip"), 1, feed.scope("a"), start, start, REGULAR, REGULAR));
            receiver.accept(new StopTime(feed.scope("trip"), 2, feed.scope("b"), start + 60, start + 60,
                    REGULAR, REGULAR));
        });
        writer.writeShapePoints(receiver -> {
            receiver.accept(new ShapePoint(feed.scope("shape"), 50.0, 19.0, 1));
            receiver.accept(new ShapePoint(feed.scope("shape"), 50.1, 19.1, 2));
        });
        writer.writeCalendar(new ScheduleCalendar.Unavailable(CalendarIssue.MISSING_FILES));
    }

    private static void awaitWaitingForWriteLock() throws SQLException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        try (var connection = source.getConnection();
             var statement = connection.prepareStatement(WAITING_FOR_WRITE_LOCK_SQL)) {
            statement.setLong(1, 0x4b524b54);
            statement.setLong(2, 0x53434844);
            while (System.nanoTime() < deadline) {
                try (var waiting = statement.executeQuery()) {
                    if (waiting.next()) return;
                }
                Thread.onSpinWait();
            }
        }
        throw new AssertionError("Cleanup did not wait for the schedule write lock");
    }

    private static List<Long> keys(String sql, FeedId feed) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(sql)) {
            statement.setString(1, feed.sourceId());
            try (var result = statement.executeQuery()) {
                var keys = new ArrayList<Long>();
                while (result.next()) keys.add(result.getLong(1));
                return keys;
            }
        }
    }
}
