package pl.krktransit.schedule.adapter.outbound.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static pl.krktransit.schedule.domain.schedule.BoardingType.COORDINATE_WITH_DRIVER;
import static pl.krktransit.schedule.domain.schedule.BoardingType.PHONE_AGENCY;
import static pl.krktransit.schedule.domain.schedule.BoardingType.REGULAR;
import static pl.krktransit.schedule.domain.schedule.BoardingType.UNAVAILABLE;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import pl.krktransit.schedule.application.importing.OutdatedVersion;
import pl.krktransit.schedule.application.importing.PublicationOutcome;
import pl.krktransit.schedule.application.port.ScheduleReader;
import pl.krktransit.schedule.application.port.ScheduleWriter;
import pl.krktransit.schedule.application.querying.LookupFailure;
import pl.krktransit.schedule.application.querying.QueryCancellation;
import pl.krktransit.schedule.application.querying.QueryCancelled;
import pl.krktransit.schedule.application.querying.ResponseBudget;
import pl.krktransit.schedule.application.querying.ResponseTooLarge;
import pl.krktransit.schedule.application.querying.ScheduleCatalog;
import pl.krktransit.schedule.application.querying.ScheduleVersionSummary;
import pl.krktransit.schedule.application.querying.ServiceDay;
import pl.krktransit.schedule.bootstrap.MigrationCommand;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.linepattern.LinePattern;
import pl.krktransit.schedule.domain.linepattern.PatternTrip;
import pl.krktransit.schedule.domain.schedule.CalendarIssue;
import pl.krktransit.schedule.domain.schedule.ProjectionState;
import pl.krktransit.schedule.domain.schedule.Route;
import pl.krktransit.schedule.domain.schedule.ScheduleCalendar;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;
import pl.krktransit.schedule.domain.schedule.ServiceDateException;
import pl.krktransit.schedule.domain.schedule.Stop;
import pl.krktransit.schedule.domain.schedule.StopTime;
import pl.krktransit.schedule.domain.schedule.Trip;
import pl.krktransit.schedule.support.ObservedDataSource;
import pl.krktransit.schedule.support.SchedulePostgresContainer;

@Testcontainers
@Timeout(60)
class ScheduleProjectionReadIT {
    private static final String OUTDATE_VERSION_SQL = "UPDATE gtfs_schedule.schedule_versions v "
            + "SET planner_format = 0, calendar_issue = NULL FROM gtfs_schedule.feeds f "
            + "WHERE f.feed_key = v.feed_key AND f.source_id = ? AND v.zip_hash = ?";
    private static final String COUNT_VERSIONS_SQL = "SELECT count(*) FROM gtfs_schedule.schedule_versions v "
            + "JOIN gtfs_schedule.feeds f ON f.feed_key = v.feed_key WHERE f.source_id = ?";
    private static final String STORED_STOP_TIMES_SQL = "SELECT t.trip_id, t.service_id, t.headsign, t.shape_id, "
            + "st.stop_sequence, st.stop_id, st.pickup_type, st.drop_off_type, st.arrival_seconds, st.departure_seconds "
            + "FROM gtfs_schedule.stop_times st "
            + "JOIN gtfs_schedule.trips t ON t.version_key = st.version_key AND t.trip_id = st.trip_id "
            + "JOIN gtfs_schedule.feeds f ON f.current_version_key = st.version_key "
            + "WHERE f.source_id = ? AND t.route_id = ?";
    private static final String ADD_PAST_VERSIONS_SQL = "WITH added AS (INSERT INTO gtfs_schedule.schedule_versions "
            + "(feed_key, zip_hash, published_at, superseded_at, planner_format) "
            + "SELECT feed_key, lpad(to_hex(number), 64, '0'), TIMESTAMPTZ '2001-01-01 00:00Z', "
            + "TIMESTAMPTZ '2001-01-02 00:00Z', 1 FROM gtfs_schedule.feeds, generate_series(1, 700) AS number "
            + "WHERE source_id = ? RETURNING version_key) "
            + "INSERT INTO gtfs_schedule.schedule_days (version_key, service_date, trips_count) "
            + "SELECT version_key, DATE '2001-01-01' + day, 2000000000 FROM added, generate_series(0, 799) AS day";
    private static final String ADD_LONG_STOPS_SQL = "INSERT INTO gtfs_schedule.stops (version_key, stop_id, stop_name) "
            + "SELECT current_version_key, 'long' || number, repeat('ż', 500) "
            + "FROM gtfs_schedule.feeds, generate_series(1, 20000) AS number WHERE source_id = ?";
    private static final String ADD_LONG_TRIPS_SQL = "INSERT INTO gtfs_schedule.trips "
            + "(version_key, trip_id, route_id, service_id) SELECT f.current_version_key, lpad(number::text, 1000, '0'), "
            + "r.route_id, 'weekday' FROM gtfs_schedule.feeds f "
            + "JOIN gtfs_schedule.routes r ON r.version_key = f.current_version_key, generate_series(1, 20000) AS number "
            + "WHERE f.source_id = ? AND r.route_type = 3";
    private static final String ADD_LONG_TRIP_CALLS_SQL = "INSERT INTO gtfs_schedule.stop_times "
            + "(version_key, trip_id, stop_sequence, stop_id, arrival_seconds, departure_seconds) "
            + "SELECT t.version_key, t.trip_id, 1, s.stop_id, 0, 0 FROM gtfs_schedule.feeds f "
            + "JOIN gtfs_schedule.trips t ON t.version_key = f.current_version_key AND length(t.trip_id) = 1000 "
            + "JOIN gtfs_schedule.stops s ON s.version_key = t.version_key AND s.stop_name = 'A' WHERE f.source_id = ?";
    private static final String ADD_LONG_STOP_SQL = "INSERT INTO gtfs_schedule.stops (version_key, stop_id, stop_name) "
            + "SELECT current_version_key, repeat('s', 1000), 'Long' FROM gtfs_schedule.feeds WHERE source_id = ?";
    private static final String ADD_VERY_LONG_TRIP_CALLS_SQL = "INSERT INTO gtfs_schedule.stop_times "
            + "(version_key, trip_id, stop_sequence, stop_id, arrival_seconds, departure_seconds) "
            + "SELECT t.version_key, t.trip_id, number, s.stop_id, 0, 0 FROM gtfs_schedule.feeds f "
            + "JOIN gtfs_schedule.trips t ON t.version_key = f.current_version_key "
            + "JOIN gtfs_schedule.stops s ON s.version_key = t.version_key AND s.stop_name = 'Long', "
            + "generate_series(2, 20001) AS number WHERE f.source_id = ?";
    private static final String ADD_WIDE_STOPS_SQL = "INSERT INTO gtfs_schedule.stops "
            + "(version_key, stop_id, stop_name, stop_desc) SELECT current_version_key, 'wide' || number, 'Wide', "
            + "repeat('x', ?) FROM gtfs_schedule.feeds, generate_series(1, ?) AS number WHERE source_id = ?";

    @Container
    private static final SchedulePostgresContainer POSTGRES = new SchedulePostgresContainer();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-17T12:00:00Z"), ZoneOffset.UTC);
    private static final ScheduleHash FIRST = new ScheduleHash("a".repeat(64));
    private static final ScheduleHash SECOND = new ScheduleHash("b".repeat(64));
    private static final ScheduleHash THIRD = new ScheduleHash("c".repeat(64));
    private static final LocalDate MONDAY = LocalDate.of(2026, 10, 5);
    private static final List<String> EVERY_SERVICE = List.of();
    private static final QueryCancellation ACTIVE = new QueryCancellation();
    private static final String BLOCKED_QUERIES_SQL =
            "SELECT count(*) FROM pg_locks WHERE NOT granted AND locktype = 'relation'";
    private static final ScheduleCalendar NO_FILES = new ScheduleCalendar.Unavailable(CalendarIssue.MISSING_FILES);
    private static DataSource source;

    @BeforeAll
    static void migrateOwnedDatabase() {
        source = POSTGRES.dataSource();
        MigrationCommand.migrate(source);
    }

    @Test
    void listsEveryAvailableVersionWithStateDaysAndIssue() throws SQLException {
        var feeds = Stream.of(uniqueFeed(), uniqueFeed()).sorted(Comparator.comparing(FeedId::sourceId)).toList();
        FeedId first = feeds.getFirst();
        FeedId second = feeds.getLast();
        publish(second, FIRST, 0, NO_FILES);
        publish(first, FIRST, 0, calendar(MONDAY));
        publish(first, SECOND, 1, NO_FILES);
        publish(first, THIRD, 2, ScheduleCalendar.of(List.of(),
                List.of(added("weekday", MONDAY), added("without trips", MONDAY.plusDays(2)))));
        outdate(first, FIRST);

        assertThat(versionsOf(reader(3), feeds)).containsExactly(
                new ScheduleVersionSummary(first, THIRD, at(2), null, 1, ProjectionState.READY,
                        List.of(new ServiceDay(MONDAY, 1), new ServiceDay(MONDAY.plusDays(1), 0),
                                new ServiceDay(MONDAY.plusDays(2), 0)), null),
                new ScheduleVersionSummary(first, SECOND, at(1), at(24 + 2), 1, ProjectionState.NO_CALENDAR,
                        List.of(), CalendarIssue.MISSING_FILES),
                new ScheduleVersionSummary(first, FIRST, at(0), at(24 + 1), 0, ProjectionState.NOT_READY,
                        List.of(), null),
                new ScheduleVersionSummary(second, FIRST, at(0), null, 1, ProjectionState.NO_CALENDAR,
                        List.of(), CalendarIssue.MISSING_FILES));
        assertThat(versionsOf(reader(24 + 1), List.of(first))).extracting(ScheduleVersionSummary::hash)
                .containsExactly(THIRD, SECOND);
    }

    @Test
    void returnsAnOrderedCatalogIncludingServicesWithoutTrips() {
        FeedId feed = uniqueFeed();
        var routes = List.of(new Route("b", "2", 900), new Route("a", "10", null), new Route("B", "1", 0));
        var stops = List.of(new Stop("ż", "Żabiniec", "01", "Dw.", 0.0, 0.0), new Stop("z", "Zabłocie", null, null, null, null),
                new Stop("Z", "Zoo", null, null, 50.1, 19.9));
        var calendar = ScheduleCalendar.of(List.of(), List.of(added("without trips", MONDAY.plusDays(1)),
                added("without trips", MONDAY), added("Weekday", MONDAY)));
        new PostgresSchedulePublication(source, CLOCK).publish(feed, FIRST,
                writer -> load(writer, routes, stops, List.of(), List.of(), calendar));

        assertThat(reader(0).catalog(feed, FIRST, ACTIVE)).isEqualTo(new ScheduleCatalog(FIRST,
                List.of(routes.get(2), routes.get(1), routes.get(0)),
                List.of(stops.get(2), stops.get(1), stops.get(0)),
                List.of(new ScheduleCatalog.Service("Weekday", List.of(MONDAY)),
                        new ScheduleCatalog.Service("without trips", List.of(MONDAY, MONDAY.plusDays(1))))));
    }

    @Test
    void keepsFeedsWithTheSameZipSeparate() {
        FeedId first = uniqueFeed();
        FeedId second = uniqueFeed();
        publish(first, FIRST, 0, calendar(MONDAY));
        publish(second, FIRST, 0, calendar(MONDAY));
        publish(second, SECOND, 0, calendar(MONDAY));
        var reader = reader(1);

        for (FeedId feed : List.of(first, second)) {
            assertThat(reader.catalog(feed, FIRST, ACTIVE).lines()).extracting(Route::id)
                    .containsExactly(feed.scope("line"));
            assertThat(tripIds(reader.linePatterns(feed, FIRST, feed.scope("line"), EVERY_SERVICE, ACTIVE)))
                    .containsExactly(feed.scope("trip"));
        }
        assertRefused(LookupFailure.Kind.VERSION_UNAVAILABLE, () -> reader.catalog(first, SECOND, ACTIVE));
        assertRefused(LookupFailure.Kind.VERSION_UNAVAILABLE,
                () -> reader.linePatterns(first, SECOND, second.scope("line"), EVERY_SERVICE, ACTIVE));
        assertThatThrownBy(() -> reader.linePatterns(first, FIRST, second.scope("line"), EVERY_SERVICE, ACTIVE))
                .isInstanceOfSatisfying(LookupFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(LookupFailure.Kind.ENTITY_NOT_FOUND))
                .hasMessageNotContaining(second.sourceId());
    }

    @Test
    void refusesUnknownFeedsAndVersionsWithoutAProjection() throws SQLException {
        FeedId feed = uniqueFeed();
        publish(feed, FIRST, 0, calendar(MONDAY));
        publish(feed, SECOND, 0, NO_FILES);
        outdate(feed, FIRST);
        var reader = reader(1);

        assertBothRefused(LookupFailure.Kind.UNKNOWN_FEED, reader, uniqueFeed(), FIRST);
        assertBothRefused(LookupFailure.Kind.PROJECTION_NOT_READY, reader, feed, FIRST);
        assertBothRefused(LookupFailure.Kind.CALENDAR_UNAVAILABLE, reader, feed, SECOND);
        assertBothRefused(LookupFailure.Kind.VERSION_UNAVAILABLE, reader, feed, THIRD);
    }

    @Test
    void patternsRebuildEveryStoredStopTime() throws SQLException {
        FeedId feed = uniqueFeed();
        var trips = new ArrayList<Trip>();
        var stopTimes = new ArrayList<StopTime>();
        addTrip(trips, stopTimes, trip("loop", "weekday", "Centrum", "s1"), 1, "a", "b", "c", "a");
        addTrip(trips, stopTimes, trip("same stop twice", "weekend", "Centrum", "s1"), 1, "a", "a", "b");
        addTrip(trips, stopTimes, trip("from zero", "weekend", "Dworzec", null), 0, "a", "b");
        addTrip(trips, stopTimes, trip("no headsign", "weekday", null, null), 0, "a", "b");
        trips.add(trip("waiting", "weekday", "Centrum", "s1"));
        stopTimes.add(new StopTime("waiting", 1, "a", 86_390, 86_410, REGULAR, UNAVAILABLE));
        stopTimes.add(new StopTime("waiting", 7, "b", 90_000, 90_000, PHONE_AGENCY, COORDINATE_WITH_DRIVER));
        for (int number = 0; number < 400; number++) {
            addTrip(trips, stopTimes, trip("frequent" + number, number % 2 == 0 ? "weekday" : "weekend", "Centrum", "s1"),
                    1, "a", "b", "c", "a");
        }
        trips.add(trip("without stops", "weekday", "Centrum", "s1"));
        trips.add(new Trip("foreign", "other", "weekday", null, "Centrum", "s1"));
        stopTimes.add(new StopTime("foreign", 1, "a", 0, 0, REGULAR, REGULAR));
        var stops = Stream.of("a", "b", "c").map(id -> new Stop(id, id, null, null, null, null)).toList();
        new PostgresSchedulePublication(source, CLOCK).publish(feed, FIRST, writer -> load(writer,
                List.of(new Route("line", "100", 3), new Route("other", "200", 3)), stops, trips, stopTimes,
                calendar(MONDAY)));
        var stored = storedStopTimes(feed, "line");

        var patterns = reader(0).linePatterns(feed, FIRST, "line", EVERY_SERVICE, ACTIVE);

        assertThat(stored).hasSize(4 + 3 + 2 + 2 + 2 + 400 * 4);
        assertThat(rebuiltStopTimes(patterns)).isEqualTo(stored);
        assertThat(patterns).extracting(pattern -> pattern.trips().getFirst().tripId())
                .containsExactly("frequent0", "from zero", "no headsign", "same stop twice", "waiting");
        assertThat(rebuiltStopTimes(reader(0).linePatterns(feed, FIRST, "line", List.of("weekend", "unknown"), ACTIVE)))
                .isEqualTo(stored.stream().filter(row -> row.contains("|weekend|")).toList()).isNotEmpty();
        assertThat(reader(0).linePatterns(feed, FIRST, "line", List.of("' OR 1=1 --", "{weekday}"), ACTIVE)).isEmpty();
    }

    @Test
    void readsStartedBeforeTheSwapFinishOnOldRowsDespiteCleanup() throws Exception {
        assertFinishesOnOldRows(feed -> reader -> versionsOf(reader, List.of(feed)));
        assertFinishesOnOldRows(feed -> reader -> reader.catalog(feed, FIRST, ACTIVE));
        assertFinishesOnOldRows(feed -> reader -> reader
                .linePatterns(feed, FIRST, feed.scope("line"), EVERY_SERVICE, ACTIVE));
    }

    @Test
    void versionListShowsExactlyOneRowPerHashDuringReplacement() throws Exception {
        FeedId feed = uniqueFeed();
        publish(feed, FIRST, 0, calendar(MONDAY));
        outdate(feed, FIRST);
        var before = versionsOf(reader(0), List.of(feed));
        var loaded = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var firstRead = new CountDownLatch(1);
        Set<List<ScheduleVersionSummary>> observed;

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var replacement = executor.submit(() -> publicationAt(0).rebuild(new OutdatedVersion(feed, FIRST),
                    writer -> loadAndWait(writer, feed, loaded, release)));
            Future<Set<List<ScheduleVersionSummary>>> reads;
            try {
                assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(versionsOf(reader(0), List.of(feed))).isEqualTo(before);
                reads = executor.submit(() -> versionsUntilReady(feed, firstRead));
                assertThat(firstRead.await(10, TimeUnit.SECONDS)).isTrue();
            } finally {
                release.countDown();
            }
            assertThat(replacement.get(20, TimeUnit.SECONDS)).isEqualTo(PublicationOutcome.REBUILT);
            observed = reads.get(20, TimeUnit.SECONDS);
        }

        assertThat(observed).hasSize(2).allSatisfy(versions -> assertThat(versions).hasSize(1));
        assertThat(observed).containsExactly(before, versionsOf(reader(0), List.of(feed)));
        assertThat(before.getFirst().state()).isEqualTo(ProjectionState.NOT_READY);
    }

    @Test
    void expiryBetweenCatalogAndPatternsGivesVersionUnavailable() {
        FeedId feed = uniqueFeed();
        publish(feed, FIRST, 0, calendar(MONDAY));
        publish(feed, SECOND, 1, calendar(MONDAY));

        assertThat(reader(24).catalog(feed, FIRST, ACTIVE).lines()).hasSize(1);
        assertThat(reader(24).linePatterns(feed, FIRST, feed.scope("line"), EVERY_SERVICE, ACTIVE)).hasSize(1);
        assertRefused(LookupFailure.Kind.VERSION_UNAVAILABLE,
                () -> reader(24 + 1).linePatterns(feed, FIRST, feed.scope("line"), EVERY_SERVICE, ACTIVE));

        publicationAt(24 + 1).purgeExpired(10_000);
        assertRefused(LookupFailure.Kind.VERSION_UNAVAILABLE,
                () -> reader(24).linePatterns(feed, FIRST, feed.scope("line"), EVERY_SERVICE, ACTIVE));
    }

    @Test
    @Timeout(180)
    void oversizedReadStopsBeforeAllRows() throws SQLException {
        FeedId feed = uniqueFeed();
        publish(feed, FIRST, 0, calendar(MONDAY));
        assertThat(add(ADD_PAST_VERSIONS_SQL, feed)).isEqualTo(560_000);
        assertThat(add(ADD_LONG_STOPS_SQL, feed)).isEqualTo(20_000);
        assertThat(add(ADD_LONG_TRIPS_SQL, feed)).isEqualTo(20_000);
        assertThat(add(ADD_LONG_TRIP_CALLS_SQL, feed)).isEqualTo(20_000);
        var past = Clock.fixed(Instant.parse("2001-01-02T12:00:00Z"), ZoneOffset.UTC);

        assertStopsEarly(560_000, past, reader -> reader.availableVersions(ACTIVE));
        assertStopsEarly(20_000, CLOCK, reader -> reader.catalog(feed, FIRST, ACTIVE));
        assertStopsEarly(20_000, CLOCK,
                reader -> reader.linePatterns(feed, FIRST, feed.scope("line"), EVERY_SERVICE, ACTIVE));
    }

    @Test
    void oversizedTripStopsBeforeItsLastStop() throws SQLException {
        FeedId feed = uniqueFeed();
        publish(feed, FIRST, 0, calendar(MONDAY));
        assertThat(add(ADD_LONG_STOP_SQL, feed)).isEqualTo(1);
        assertThat(add(ADD_VERY_LONG_TRIP_CALLS_SQL, feed)).isEqualTo(20_000);

        assertStopsEarly(20_000, CLOCK,
                reader -> reader.linePatterns(feed, FIRST, feed.scope("line"), EVERY_SERVICE, ACTIVE));
    }

    @Test
    void wideHeadsignIsSentOncePerTrip() {
        FeedId feed = uniqueFeed();
        publishTrips(feed, "x".repeat(2_000_000), 500, "trip");
        var observed = ObservedDataSource.countingRows(source);

        var patterns = new PostgresScheduleReader(observed, CLOCK)
                .linePatterns(feed, FIRST, "line", EVERY_SERVICE, ACTIVE);

        assertThat(patterns).singleElement().satisfies(pattern -> assertThat(pattern.stops()).hasSize(500));
        assertThat(observed.batchSizes()).hasSize(2);
        assertThat(observed.readBytes()).isBetween(2_000_000L, 2_100_000L);
        assertThat(observed.largestUnbatchedRead()).isLessThanOrEqualTo(1);
    }

    @Test
    void wideStopsShrinkOnlyTheirOwnBatches() throws SQLException {
        FeedId feed = uniqueFeed();
        publishTrips(feed, null, 1_200, "trip");
        addWideStops(feed, 2_000_000, 500);

        var observed = refusedCatalog(feed);

        assertThat(observed.batchSizes()).hasSize(4).last().isEqualTo(List.of(500, 500, 203));
        assertThat(observed.largestUnbatchedRead()).isLessThanOrEqualTo(1);
    }

    @Test
    void rowWiderThanTheWholeResponseIsNeverLoaded() throws SQLException {
        FeedId feed = uniqueFeed();
        publish(feed, FIRST, 0, calendar(MONDAY));
        addWideStops(feed, ResponseBudget.MAX_BYTES, 1);

        assertThat(refusedCatalog(feed).batchSizes()).hasSize(3);
    }

    @ParameterizedTest
    @ValueSource(strings = {"schedule_versions", "routes", "stop_times"})
    void cancellationEndsAQueryBlockedInPostgres(String table) throws Exception {
        FeedId feed = uniqueFeed();
        publishTrips(feed, null, 2, "trip");
        var cancellation = new QueryCancellation();
        try (var lock = source.getConnection(); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            lock.setAutoCommit(false);
            try (var statement = lock.prepareStatement(
                    "LOCK TABLE gtfs_schedule." + table + " IN ACCESS EXCLUSIVE MODE")) {
                statement.execute();
            }
            var result = executor.submit(
                    () -> reader(0).linePatterns(feed, FIRST, "line", EVERY_SERVICE, cancellation));
            try {
                awaitBlockedQueries(1);
                cancellation.cancel();
                assertThatThrownBy(() -> result.get(5, TimeUnit.SECONDS)).hasCauseInstanceOf(QueryCancelled.class);
                awaitBlockedQueries(0);
            } finally {
                lock.rollback();
            }
        }
        assertThat(reader(0).linePatterns(feed, FIRST, "line", EVERY_SERVICE, ACTIVE)).hasSize(1);
    }

    @Test
    void cancellationBetweenQueriesStopsTheNextOne() {
        FeedId feed = uniqueFeed();
        publishTrips(feed, null, 2, "trip");
        var cancellation = new QueryCancellation();
        cancellation.cancel();

        assertThatThrownBy(() -> reader(0).catalog(feed, FIRST, cancellation)).isInstanceOf(QueryCancelled.class);
        assertThatThrownBy(() -> reader(0).availableVersions(cancellation)).isInstanceOf(QueryCancelled.class);
    }

    @Test
    void ordinaryRowsAreReadInFullBatches() {
        FeedId feed = uniqueFeed();
        publishTrips(feed, "Dworzec Główny Zachód", 1_200, "first", "second");
        var observed = ObservedDataSource.countingRows(source);
        var reader = new PostgresScheduleReader(observed, CLOCK);

        assertThat(reader.catalog(feed, FIRST, ACTIVE).stops()).hasSize(1_200);
        assertThat(observed.batchSizes().get(3)).startsWith(500, 500, 200);
        assertThat(reader.linePatterns(feed, FIRST, "line", EVERY_SERVICE, ACTIVE)).hasSize(1);
        assertThat(observed.batchSizes().getLast()).startsWith(500, 500, 500, 500, 400);
    }

    @Test
    void longStopIdsStopATripNoLongerThanAnEarlierOne() {
        FeedId feed = uniqueFeed();
        var trips = List.of(trip("a short ids", "weekday", null, null), trip("b long ids", "weekday", null, null));
        String longId = "s".repeat(4_000);
        var stopTimes = new ArrayList<StopTime>();
        for (int sequence = 0; sequence < 5_000; sequence++) {
            stopTimes.add(new StopTime("a short ids", sequence, "s", 0, 0, REGULAR, REGULAR));
            stopTimes.add(new StopTime("b long ids", sequence, longId, 0, 0, REGULAR, REGULAR));
        }
        publishLine(feed, List.of(stop("s"), stop(longId)), trips, stopTimes);

        var observed = refusedRead(CLOCK, reader -> reader.linePatterns(feed, FIRST, "line", EVERY_SERVICE, ACTIVE));

        assertThat(observed.readRows()).isBetween(10_000, 13_000);
    }

    @Test
    void repeatedLargestPatternCountsOnce() {
        FeedId feed = uniqueFeed();
        publishTrips(feed, "x".repeat(3_000_000), 2, "first", "second", "third");

        var observed = ObservedDataSource.countingRows(source);

        var patterns = new PostgresScheduleReader(observed, CLOCK)
                .linePatterns(feed, FIRST, "line", EVERY_SERVICE, ACTIVE);

        assertThat(tripIds(patterns)).containsExactly("first", "second", "third");
        assertThat(observed.batchSizes().getLast()).startsWith(3, 3);
    }

    private static void awaitBlockedQueries(int expected) throws SQLException, InterruptedException {
        try (var connection = source.getConnection();
             var statement = connection.prepareStatement(BLOCKED_QUERIES_SQL)) {
            for (int attempt = 0; attempt < 100; attempt++) {
                try (var result = statement.executeQuery()) {
                    result.next();
                    if (result.getInt(1) == expected) return;
                }
                Thread.sleep(50);
            }
        }
        throw new AssertionError("Expected " + expected + " blocked queries");
    }

    private static void assertStopsEarly(int allRows, Clock clock, Consumer<ScheduleReader> read) {
        var observed = refusedRead(clock, read);

        assertThat(observed.readRows()).isBetween(1_000, allRows / 2);
        assertThat(observed.largestUnbatchedRead()).isLessThanOrEqualTo(1);
    }

    private static ObservedDataSource refusedRead(Clock clock, Consumer<ScheduleReader> read) {
        var observed = ObservedDataSource.countingRows(source);

        assertThatThrownBy(() -> read.accept(new PostgresScheduleReader(observed, clock)))
                .isInstanceOfSatisfying(ResponseTooLarge.class, failure -> assertThat(failure.minimumBytes())
                        .isBetween(ResponseBudget.MAX_BYTES + 1L, ResponseBudget.MAX_BYTES + 1_000L));
        return observed;
    }

    private static ObservedDataSource refusedCatalog(FeedId feed) {
        var observed = ObservedDataSource.countingRows(source);

        assertThatThrownBy(() -> new PostgresScheduleReader(observed, CLOCK).catalog(feed, FIRST, ACTIVE))
                .isInstanceOf(ResponseTooLarge.class);
        return observed;
    }

    private static <T> void assertFinishesOnOldRows(Function<FeedId, Function<ScheduleReader, T>> readOf)
            throws Exception {
        FeedId feed = uniqueFeed();
        var read = readOf.apply(feed);
        publish(feed, FIRST, 0, calendar(MONDAY, MONDAY.plusDays(799)));
        T old = read.apply(reader(0));
        var observed = ObservedDataSource.pausingAfterRow(source, 1);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = executor.submit(() -> read.apply(new PostgresScheduleReader(observed, CLOCK)));
            try {
                assertThat(observed.awaitPause()).isTrue();
                outdate(feed, FIRST);
                assertThat(publicationAt(0).rebuild(new OutdatedVersion(feed, FIRST),
                        writer -> loadReplacement(writer, feed))).isEqualTo(PublicationOutcome.REBUILT);
                assertThat(countVersions(feed)).isEqualTo(2);
                publicationAt(24).purgeExpired(10_000);
                assertThat(countVersions(feed)).isEqualTo(1);
            } finally {
                observed.release();
            }
            assertThat(result.get(20, TimeUnit.SECONDS)).isEqualTo(old);
        }
        assertThat(read.apply(reader(0))).isNotEqualTo(old);
    }

    private static Set<List<ScheduleVersionSummary>> versionsUntilReady(FeedId feed, CountDownLatch firstRead) {
        var observed = new LinkedHashSet<List<ScheduleVersionSummary>>();
        boolean ready = false;
        while (!ready && !Thread.currentThread().isInterrupted()) {
            var versions = versionsOf(reader(0), List.of(feed));
            observed.add(versions);
            firstRead.countDown();
            ready = versions.stream().anyMatch(version -> version.state() == ProjectionState.READY);
        }
        return observed;
    }

    private static List<ScheduleVersionSummary> versionsOf(ScheduleReader reader, List<FeedId> feeds) {
        return reader.availableVersions(ACTIVE).stream().filter(version -> feeds.contains(version.feed())).toList();
    }

    private static List<String> tripIds(List<LinePattern> patterns) {
        return patterns.stream().flatMap(pattern -> pattern.trips().stream()).map(PatternTrip::tripId).toList();
    }

    private static List<String> rebuiltStopTimes(List<LinePattern> patterns) {
        return patterns.stream().flatMap(pattern -> pattern.trips().stream()
                .flatMap(trip -> rebuiltStopTimes(pattern, trip))).sorted().toList();
    }

    private static Stream<String> rebuiltStopTimes(LinePattern pattern, PatternTrip trip) {
        assertThat(trip.arrivalSeconds()).hasSameSizeAs(pattern.stops());
        var departures = trip.departureSeconds().isEmpty() ? trip.arrivalSeconds() : trip.departureSeconds();
        return IntStream.range(0, pattern.stops().size()).mapToObj(index -> {
            var stop = pattern.stops().get(index);
            return row(trip.tripId(), trip.serviceId(), pattern.headsign(), pattern.shapeId(), stop.sequence(),
                    stop.stopId(), stop.pickup().code(), stop.dropOff().code(), trip.arrivalSeconds().get(index),
                    departures.get(index));
        });
    }

    private static List<String> storedStopTimes(FeedId feed, String routeId) throws SQLException {
        try (var connection = source.getConnection();
             var statement = connection.prepareStatement(STORED_STOP_TIMES_SQL)) {
            statement.setString(1, feed.sourceId());
            statement.setString(2, routeId);
            try (var result = statement.executeQuery()) {
                var rows = new ArrayList<String>();
                while (result.next()) {
                    var values = new Object[10];
                    for (int column = 0; column < values.length; column++) values[column] = result.getObject(column + 1);
                    rows.add(row(values));
                }
                return rows.stream().sorted().toList();
            }
        }
    }

    private static String row(Object... values) {
        return String.join("|", Stream.of(values).map(String::valueOf).toList());
    }

    private static void assertBothRefused(LookupFailure.Kind kind, ScheduleReader reader, FeedId feed,
                                          ScheduleHash hash) {
        assertRefused(kind, () -> reader.catalog(feed, hash, ACTIVE));
        assertRefused(kind, () -> reader.linePatterns(feed, hash, "unknown line", EVERY_SERVICE, ACTIVE));
    }

    private static void assertRefused(LookupFailure.Kind kind, Runnable read) {
        assertThatThrownBy(read::run).isInstanceOfSatisfying(LookupFailure.class,
                failure -> assertThat(failure.kind()).isEqualTo(kind));
    }

    private static PostgresScheduleReader reader(int hour) {
        return new PostgresScheduleReader(source, clockAt(hour));
    }

    private static PostgresSchedulePublication publicationAt(int hour) {
        return new PostgresSchedulePublication(source, clockAt(hour));
    }

    private static Clock clockAt(int hour) {
        return Clock.offset(CLOCK, Duration.ofHours(hour));
    }

    private static Instant at(int hour) {
        return clockAt(hour).instant();
    }

    private static void publish(FeedId feed, ScheduleHash hash, int hour, ScheduleCalendar calendar) {
        publicationAt(hour).publish(feed, hash, writer -> load(writer, feed, "A", 36_000, calendar));
    }

    private static void outdate(FeedId feed, ScheduleHash hash) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(OUTDATE_VERSION_SQL)) {
            statement.setString(1, feed.sourceId());
            statement.setString(2, hash.value());
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }

    private static int add(String sql, FeedId feed) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(sql)) {
            statement.setString(1, feed.sourceId());
            return statement.executeUpdate();
        }
    }

    private static void addWideStops(FeedId feed, int descriptionLength, int count) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(ADD_WIDE_STOPS_SQL)) {
            statement.setInt(1, descriptionLength);
            statement.setInt(2, count);
            statement.setString(3, feed.sourceId());
            assertThat(statement.executeUpdate()).isEqualTo(count);
        }
    }

    private static long countVersions(FeedId feed) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(COUNT_VERSIONS_SQL)) {
            statement.setString(1, feed.sourceId());
            try (var result = statement.executeQuery()) {
                result.next();
                return result.getLong(1);
            }
        }
    }

    private static void loadAndWait(ScheduleWriter writer, FeedId feed, CountDownLatch loaded, CountDownLatch release) {
        loadReplacement(writer, feed);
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

    private static void loadReplacement(ScheduleWriter writer, FeedId feed) {
        load(writer, feed, "Renamed", 37_000, calendar(MONDAY.plusDays(1)));
    }

    private static void load(ScheduleWriter writer, FeedId feed, String stopName, int start, ScheduleCalendar calendar) {
        load(writer, List.of(new Route(feed.scope("line"), "100", 3)),
                List.of(new Stop(feed.scope("stop"), stopName, null, null, 50.0, 19.0)),
                List.of(new Trip(feed.scope("trip"), feed.scope("line"), "weekday", 0, "Centrum", null)),
                List.of(new StopTime(feed.scope("trip"), 1, feed.scope("stop"), start, start, REGULAR, REGULAR)),
                calendar);
    }

    private static void load(ScheduleWriter writer, List<Route> routes, List<Stop> stops, List<Trip> trips,
                             List<StopTime> stopTimes, ScheduleCalendar calendar) {
        writer.writeRoutes(routes::forEach);
        writer.writeStops(stops::forEach);
        writer.writeTrips(trips::forEach);
        writer.writeStopTimes(stopTimes::forEach);
        writer.writeShapePoints(receiver -> {});
        writer.writeCalendar(calendar);
    }

    private static void publishTrips(FeedId feed, String headsign, int stopsCount, String... tripIds) {
        var stopIds = IntStream.range(0, stopsCount).mapToObj(number -> "stop" + number).toArray(String[]::new);
        var trips = new ArrayList<Trip>();
        var stopTimes = new ArrayList<StopTime>();
        for (String id : tripIds) addTrip(trips, stopTimes, trip(id, "weekday", headsign, null), 1, stopIds);
        publishLine(feed, Stream.of(stopIds).map(ScheduleProjectionReadIT::stop).toList(), trips, stopTimes);
    }

    private static void publishLine(FeedId feed, List<Stop> stops, List<Trip> trips, List<StopTime> stopTimes) {
        publicationAt(0).publish(feed, FIRST, writer -> load(writer, List.of(new Route("line", "100", 3)), stops,
                trips, stopTimes, calendar(MONDAY)));
    }

    private static Stop stop(String id) {
        return new Stop(id, id, null, null, null, null);
    }

    private static Trip trip(String id, String service, String headsign, String shape) {
        return new Trip(id, "line", service, null, headsign, shape);
    }

    private static void addTrip(List<Trip> trips, List<StopTime> stopTimes, Trip trip, int firstSequence,
                                String... stops) {
        int start = 80_000 + trips.size();
        trips.add(trip);
        for (int index = 0; index < stops.length; index++) {
            stopTimes.add(new StopTime(trip.id(), firstSequence + index, stops[index], start + index * 60,
                    start + index * 60, REGULAR, index == 0 ? UNAVAILABLE : REGULAR));
        }
    }

    private static ScheduleCalendar calendar(LocalDate... dates) {
        return ScheduleCalendar.of(List.of(), Stream.of(dates).map(date -> added("weekday", date)).toList());
    }

    private static ServiceDateException added(String service, LocalDate date) {
        return new ServiceDateException(service, date, ServiceDateException.Type.ADDED);
    }

    private static FeedId uniqueFeed() {
        return new FeedId("testcity", "pg" + UUID.randomUUID().toString().replace("-", ""));
    }
}
