package pl.krktransit.schedule.adapter.outbound.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import pl.krktransit.schedule.adapter.inbound.scheduling.CycleResult;
import pl.krktransit.schedule.adapter.inbound.scheduling.ImportCycleRunner;
import pl.krktransit.schedule.adapter.outbound.archive.ContentAddressedArchiveStore;
import pl.krktransit.schedule.adapter.outbound.gtfscsv.StreamingGtfsParser;
import pl.krktransit.schedule.application.importing.DownloadedFeed;
import pl.krktransit.schedule.application.importing.ImportFailure;
import pl.krktransit.schedule.application.importing.ImportFeed;
import pl.krktransit.schedule.application.importing.PublicationOutcome;
import pl.krktransit.schedule.application.importing.RebuildOutdatedVersion;
import pl.krktransit.schedule.application.port.FeedDownloader;
import pl.krktransit.schedule.application.port.FeedParser;
import pl.krktransit.schedule.bootstrap.MigrationCommand;
import pl.krktransit.schedule.domain.feed.FeedConfig;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;
import pl.krktransit.schedule.support.GtfsFixtures;
import pl.krktransit.schedule.support.SchedulePostgresContainer;

@Testcontainers
@Timeout(60)
class VersionBackfillIT {
    private static final String RESET_SCHEDULE_SQL = "TRUNCATE TABLE gtfs_schedule.feeds CASCADE";
    private static final String OUTDATE_VERSIONS_SQL =
            "UPDATE gtfs_schedule.schedule_versions SET planner_format = 0, calendar_issue = NULL";
    private static final String REMOVE_DAYS_SQL = "TRUNCATE TABLE gtfs_schedule.service_days, gtfs_schedule.schedule_days";
    private static final String VERSIONS_SQL = "SELECT concat_ws('|', v.zip_hash, v.planner_format, "
            + "to_char(v.published_at AT TIME ZONE 'UTC', 'DD HH24:MI'), "
            + "coalesce(to_char(v.superseded_at AT TIME ZONE 'UTC', 'DD HH24:MI'), 'none'), "
            + "coalesce(to_char(v.deleting_at AT TIME ZONE 'UTC', 'DD HH24:MI'), 'none'), "
            + "CASE WHEN f.current_version_key = v.version_key THEN 'current' ELSE 'past' END, "
            + "(SELECT count(*) FROM gtfs_schedule.schedule_days d WHERE d.version_key = v.version_key) || ' days') "
            + "FROM gtfs_schedule.schedule_versions v JOIN gtfs_schedule.feeds f ON f.feed_key = v.feed_key "
            + "ORDER BY v.version_key";
    private static final String EXPIRED_ROWS_SQL = "WITH expired AS (SELECT version_key "
            + "FROM gtfs_schedule.schedule_versions WHERE superseded_at IS NOT NULL) SELECT "
            + "(SELECT count(*) FROM gtfs_schedule.stop_times JOIN expired USING (version_key)) "
            + "+ (SELECT count(*) FROM gtfs_schedule.shape_points JOIN expired USING (version_key)) "
            + "+ (SELECT count(*) FROM gtfs_schedule.trips JOIN expired USING (version_key)) "
            + "+ (SELECT count(*) FROM gtfs_schedule.stops JOIN expired USING (version_key)) "
            + "+ (SELECT count(*) FROM gtfs_schedule.routes JOIN expired USING (version_key)) "
            + "+ (SELECT count(*) FROM gtfs_schedule.service_days JOIN expired USING (version_key)) "
            + "+ (SELECT count(*) FROM expired)";
    private static final String WAITING_FOR_WRITE_LOCK_SQL = "SELECT 1 FROM pg_locks "
            + "WHERE locktype = 'advisory' AND classid = ? AND objid = ? AND NOT granted";

    @Container
    private static final SchedulePostgresContainer POSTGRES = new SchedulePostgresContainer();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-17T12:00:00Z"), ZoneOffset.UTC);
    private static final FeedConfig FEED =
            new FeedConfig(new FeedId("krakow", "mpk"), URI.create("https://fixture.test/mpk"));
    private static final byte[] FIRST = GtfsFixtures.zip(GtfsFixtures.tablesWithCalendar("25:30:00"));
    private static final byte[] SECOND = GtfsFixtures.zip(GtfsFixtures.tablesWithCalendar("25:29:00"));
    private static final byte[] THIRD = GtfsFixtures.zip(GtfsFixtures.tablesWithCalendar("25:28:00"));
    private static final FeedParser PARSER = new StreamingGtfsParser(1024 * 1024);
    private static final FeedDownloader UNAVAILABLE = feed -> {
        throw new ImportFailure(ImportFailure.Kind.DOWNLOAD, "Provider is down");
    };
    private static DataSource source;
    @TempDir Path temporary;
    private Path archives;

    @BeforeAll
    static void migrateOwnedDatabase() {
        source = POSTGRES.dataSource();
        MigrationCommand.migrate(source);
    }

    @BeforeEach
    void resetOwnedDatabaseAndArchive() throws SQLException {
        execute(RESET_SCHEDULE_SQL);
        archives = temporary.resolve("archives");
    }

    @Test
    void rebuildsCurrentAndSupersededVersionsKeepingDates() throws SQLException {
        published(FIRST, SECOND);
        outdateVersions();

        backfillAt(2, PARSER);

        var rebuilt = List.of(
                hash(FIRST) + "|0|17 12:00|17 13:00|17 14:00|past|0 days",
                hash(SECOND) + "|0|17 13:00|17 14:00|17 14:00|past|0 days",
                hash(SECOND) + "|1|17 13:00|none|none|current|7 days",
                hash(FIRST) + "|1|17 12:00|17 13:00|none|past|7 days");
        assertThat(versions()).isEqualTo(rebuilt);

        backfillAt(3, (feed, zip, writer) -> { throw new AssertionError("Nothing is left to rebuild"); });
        assertThat(versions()).isEqualTo(rebuilt);
    }

    @Test
    void cleanupRemovesServiceDaysInBatches() throws SQLException {
        published(FIRST, SECOND);
        long expected = count(EXPIRED_ROWS_SQL);

        assertThat(publicationAt(25).purgeExpired(2)).isEqualTo(expected);
        assertThat(versions()).containsExactly(hash(SECOND) + "|1|17 13:00|none|none|current|7 days");
    }

    @Test
    void interruptedRebuildRollsBackAndTheNextCycleCompletesIt() throws Exception {
        published(FIRST);
        outdateVersions();
        var loaded = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        try (var executor = Executors.newSingleThreadExecutor();
             var runner = runnerAt(1, UNAVAILABLE, parsingThenWaiting(loaded, release))) {
            try {
                var cycle = executor.submit(runner::runCycle);
                assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
                runner.close();
                assertThatThrownBy(() -> cycle.get(20, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                        .cause().isInstanceOfSatisfying(ImportFailure.class,
                                failure -> assertThat(failure.kind()).isEqualTo(ImportFailure.Kind.CANCELLED));
            } finally {
                release.countDown();
            }
        }
        assertThat(versions()).containsExactly(hash(FIRST) + "|0|17 12:00|none|none|current|0 days");

        backfillAt(2, PARSER);
        assertThat(versions()).containsExactly(
                hash(FIRST) + "|0|17 12:00|17 14:00|17 14:00|past|0 days",
                hash(FIRST) + "|1|17 12:00|none|none|current|7 days");
    }

    @Test
    void repeatedDownloadRepairsCopyAndProjectionThenBackfillReadsTheCopy() throws Exception {
        published(FIRST);
        outdateVersions();
        Files.writeString(archivedCopy(FIRST), "damaged");

        backfillAt(1, PARSER);
        assertThat(versions()).containsExactly(hash(FIRST) + "|0|17 12:00|none|none|current|0 days");

        assertThat(importAt(2, FIRST)).isEqualTo(PublicationOutcome.REBUILT);
        assertThat(archivedCopy(FIRST)).hasBinaryContent(FIRST);
        assertThat(versions()).containsExactly(
                hash(FIRST) + "|0|17 12:00|17 14:00|17 14:00|past|0 days",
                hash(FIRST) + "|1|17 12:00|none|none|current|7 days");

        outdateVersions();
        backfillAt(3, PARSER);
        assertThat(versions()).containsExactly(
                hash(FIRST) + "|0|17 12:00|17 14:00|17 14:00|past|0 days",
                hash(FIRST) + "|0|17 12:00|17 15:00|17 15:00|past|0 days",
                hash(FIRST) + "|1|17 12:00|none|none|current|7 days");
    }

    @Test
    void restoringAnOldFormatVersionPublishesItAgain() throws SQLException {
        published(FIRST, SECOND);
        outdateVersions();

        assertThat(importAt(2, FIRST)).isEqualTo(PublicationOutcome.PUBLISHED);

        assertThat(versions()).containsExactly(
                hash(FIRST) + "|0|17 12:00|17 13:00|17 14:00|past|0 days",
                hash(SECOND) + "|0|17 13:00|17 14:00|17 14:00|past|0 days",
                hash(FIRST) + "|1|17 14:00|none|none|current|7 days",
                hash(SECOND) + "|1|17 13:00|17 14:00|none|past|7 days");
    }

    @Test
    void cleanupDuringBackfillKeepsAvailableVersions() throws Exception {
        published(FIRST, SECOND, THIRD);
        outdateVersions();
        Files.delete(archivedCopy(SECOND));
        var loaded = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor();
             var runner = runnerAt(25, UNAVAILABLE, parsingThenWaiting(loaded, release))) {
            Future<CycleResult> cycle;
            Future<Long> cleanup;
            try {
                cycle = executor.submit(runner::runCycle);
                assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(runner.cleanExpired(100)).isZero();
                cleanup = executor.submit(() -> publicationAt(25).purgeExpired(100));
                awaitWaitingForWriteLock();
                assertThat(cleanup).isNotDone();
            } finally {
                release.countDown();
            }
            assertThat(cycle.get(20, TimeUnit.SECONDS).skipped()).isFalse();
            assertThat(cleanup.get(20, TimeUnit.SECONDS)).isPositive();
        }

        assertThat(versions()).containsExactly(
                hash(SECOND) + "|0|17 13:00|17 14:00|none|past|0 days",
                hash(THIRD) + "|0|17 14:00|18 13:00|18 13:00|past|0 days",
                hash(THIRD) + "|1|17 14:00|none|none|current|7 days");
        var reader = new PostgresScheduleReader(source, clockAt(25));
        for (byte[] available : List.of(SECOND, THIRD)) {
            assertThat(reader.tripContext(hashOf(available), FEED.id().scope("001")).stops()).hasSize(3);
        }
    }

    private void published(byte[]... zips) {
        for (int hour = 0; hour < zips.length; hour++) {
            assertThat(importAt(hour, zips[hour])).isEqualTo(PublicationOutcome.PUBLISHED);
        }
    }

    private PublicationOutcome importAt(int hour, byte[] zip) {
        try (var runner = runnerAt(hour, feed -> downloaded(zip), PARSER)) {
            var result = runner.runCycle();
            assertThat(result.allOk()).isTrue();
            return result.outcomes().getFirst().publication();
        }
    }

    private void backfillAt(int hour, FeedParser parser) {
        try (var runner = runnerAt(hour, UNAVAILABLE, parser)) {
            assertThat(runner.runCycle().outcomes()).singleElement().satisfies(
                    outcome -> assertThat(outcome.failure().kind()).isEqualTo(ImportFailure.Kind.DOWNLOAD));
        }
    }

    private ImportCycleRunner runnerAt(int hour, FeedDownloader downloader, FeedParser parser) {
        var publication = publicationAt(hour);
        var store = new ContentAddressedArchiveStore(archives);
        return new ImportCycleRunner(List.of(FEED), downloader, new ImportFeed(publication, store, parser),
                new RebuildOutdatedVersion(publication, store, parser), publication, 1, 1);
    }

    private static PostgresSchedulePublication publicationAt(int hour) {
        return new PostgresSchedulePublication(source, clockAt(hour));
    }

    private static Clock clockAt(int hour) {
        return Clock.offset(CLOCK, Duration.ofHours(hour));
    }

    private static FeedParser parsingThenWaiting(CountDownLatch loaded, CountDownLatch release) {
        return (feed, zip, writer) -> {
            PARSER.parse(feed, zip, writer);
            loaded.countDown();
            try {
                if (!release.await(20, TimeUnit.SECONDS)) {
                    throw new AssertionError("Test did not release the blocked rebuild");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        };
    }

    private DownloadedFeed downloaded(byte[] zip) {
        try {
            Path path = Files.createTempFile(temporary, "download-", ".zip");
            return new DownloadedFeed(Files.write(path, zip), hashOf(zip));
        } catch (IOException failure) {
            throw new AssertionError(failure);
        }
    }

    private Path archivedCopy(byte[] zip) {
        return archives.resolve(hash(zip) + ".zip");
    }

    private static ScheduleHash hashOf(byte[] zip) {
        return new ScheduleHash(hash(zip));
    }

    private static String hash(byte[] zip) {
        return GtfsFixtures.hash(zip);
    }

    private static void outdateVersions() throws SQLException {
        execute(OUTDATE_VERSIONS_SQL);
        execute(REMOVE_DAYS_SQL);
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

    private static void execute(String sql) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static long count(String sql) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(sql);
             var result = statement.executeQuery()) {
            result.next();
            return result.getLong(1);
        }
    }

    private static List<String> versions() throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(VERSIONS_SQL);
             var result = statement.executeQuery()) {
            var versions = new ArrayList<String>();
            while (result.next()) versions.add(result.getString(1));
            return versions;
        }
    }
}
