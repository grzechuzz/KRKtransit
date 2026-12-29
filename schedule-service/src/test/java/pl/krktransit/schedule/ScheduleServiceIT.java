package pl.krktransit.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static pl.krktransit.schedule.support.LiveScheduleApplication.SOURCES;

import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import pl.krktransit.schedule.adapter.inbound.scheduling.ImportCycleRunner;
import pl.krktransit.schedule.application.importing.ImportFailure;
import pl.krktransit.schedule.application.importing.PublicationOutcome;
import pl.krktransit.schedule.contracts.v1.CalendarIssue;
import pl.krktransit.schedule.contracts.v1.CatalogLine;
import pl.krktransit.schedule.contracts.v1.CatalogService;
import pl.krktransit.schedule.contracts.v1.CatalogStop;
import pl.krktransit.schedule.contracts.v1.FeedId;
import pl.krktransit.schedule.contracts.v1.GetCurrentHashRequest;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsRequest;
import pl.krktransit.schedule.contracts.v1.GetLineRoutesRequest;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogRequest;
import pl.krktransit.schedule.contracts.v1.GetShapeRequest;
import pl.krktransit.schedule.contracts.v1.GetTripContextRequest;
import pl.krktransit.schedule.contracts.v1.GetTripContextResponse;
import pl.krktransit.schedule.contracts.v1.ListScheduleVersionsRequest;
import pl.krktransit.schedule.contracts.v1.ListScheduleVersionsResponse;
import pl.krktransit.schedule.contracts.v1.PatternTrip;
import pl.krktransit.schedule.contracts.v1.ProjectionState;
import pl.krktransit.schedule.contracts.v1.ScheduleServiceGrpc.ScheduleServiceBlockingStub;
import pl.krktransit.schedule.contracts.v1.ScheduleVersion;
import pl.krktransit.schedule.contracts.v1.ServiceDay;
import pl.krktransit.schedule.contracts.v1.ShapePoint;
import pl.krktransit.schedule.support.GtfsFixtures;
import pl.krktransit.schedule.support.LiveScheduleApplication;
import pl.krktransit.schedule.support.LiveScheduleApplication.FixtureProvider;
import pl.krktransit.schedule.support.LiveScheduleApplication.LiveClient;
import pl.krktransit.schedule.support.SchedulePostgresContainer;

@Testcontainers
@Timeout(60)
class ScheduleServiceIT {
    private static final String RUNTIME_USER = "schedule_runtime_test";
    private static final String RUNTIME_PASSWORD = "disposable-runtime-only";
    private static final String CREATE_RUNTIME_ROLE_SQL =
            "CREATE ROLE " + RUNTIME_USER + " LOGIN PASSWORD '" + RUNTIME_PASSWORD + "'";
    private static final String GRANT_DATABASE_ACCESS_SQL =
            "GRANT CONNECT ON DATABASE krk_schedule_test TO " + RUNTIME_USER;
    private static final String GRANT_SCHEMA_ACCESS_SQL = "GRANT USAGE ON SCHEMA gtfs_schedule TO " + RUNTIME_USER;
    private static final String GRANT_TABLE_ACCESS_SQL = """
            GRANT SELECT, INSERT, UPDATE, DELETE ON gtfs_schedule.feeds,
            gtfs_schedule.schedule_versions, gtfs_schedule.routes, gtfs_schedule.stops,
            gtfs_schedule.trips, gtfs_schedule.stop_times, gtfs_schedule.shape_points,
            gtfs_schedule.service_days, gtfs_schedule.schedule_days
            TO schedule_runtime_test
            """;
    private static final String GRANT_SEQUENCE_ACCESS_SQL =
            "GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA gtfs_schedule TO " + RUNTIME_USER;
    private static final String RESET_SCHEDULE_SQL = "TRUNCATE TABLE gtfs_schedule.feeds CASCADE";
    private static final String OUTDATE_VERSION_SQL = "UPDATE gtfs_schedule.schedule_versions v "
            + "SET planner_format = 0, calendar_issue = NULL FROM gtfs_schedule.feeds f "
            + "WHERE f.feed_key = v.feed_key AND f.source_id = ?";
    private static final String BLOCK_SCHEDULE_DAYS_SQL =
            "LOCK TABLE gtfs_schedule.schedule_days IN ACCESS EXCLUSIVE MODE";
    private static final String BLOCKED_READS_SQL = "SELECT count(*) FROM pg_locks "
            + "WHERE relation = 'gtfs_schedule.schedule_days'::regclass AND mode = 'AccessShareLock' AND NOT granted";
    private static final String HASH = "a".repeat(64);
    private static final List<Consumer<ScheduleServiceBlockingStub>> PROJECTION_CALLS = List.of(
            stub -> stub.listScheduleVersions(ListScheduleVersionsRequest.getDefaultInstance()),
            stub -> stub.getScheduleCatalog(catalogRequest(HASH, "mpk")),
            stub -> stub.getLinePatterns(patternsRequest(HASH, "mpk")));

    @Container
    private static final SchedulePostgresContainer POSTGRES = new SchedulePostgresContainer();
    @TempDir Path temporary;

    @BeforeAll
    static void migratePackagedApplicationAndCreateRuntimeRole(@TempDir Path outputDirectory) throws Exception {
        Path executable = Path.of("target", "schedule-service-0.1.0.jar").toAbsolutePath();
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", executable.toString(), "--migrate");
        builder.environment().put("SCHEDULE_DB_URL", POSTGRES.getJdbcUrl());
        builder.environment().put("SCHEDULE_DB_USER", POSTGRES.getUsername());
        builder.environment().put("SCHEDULE_DB_PASSWORD", POSTGRES.getPassword());
        Path output = outputDirectory.resolve("migration.log");
        builder.redirectErrorStream(true).redirectOutput(output.toFile());
        Process process = builder.start();
        try {
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).as("packaged migration terminated").isTrue();
            assertThat(process.exitValue()).withFailMessage("Migration failed:%n%s", Files.readString(output)).isZero();
        } finally {
            process.destroyForcibly();
        }
        try (var connection = POSTGRES.dataSource().getConnection(); var sql = connection.createStatement()) {
            sql.execute(CREATE_RUNTIME_ROLE_SQL);
            sql.execute(GRANT_DATABASE_ACCESS_SQL);
            sql.execute(GRANT_SCHEMA_ACCESS_SQL);
            sql.execute(GRANT_TABLE_ACCESS_SQL);
            sql.execute(GRANT_SEQUENCE_ACCESS_SQL);
        }
    }

    @BeforeEach
    void resetOwnedDatabase() throws SQLException {
        try (var connection = POSTGRES.dataSource().getConnection(); var sql = connection.createStatement()) {
            sql.execute(RESET_SCHEDULE_SQL);
        }
    }

    @Test
    void lineRoutesUseCurrentVersionsAcrossFeedsAndIgnoreDirectionIdsAndShapeVariants() {
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> {
            var tables = GtfsFixtures.lineRoutes();
            try (var provider = new FixtureProvider(GtfsFixtures.zip(tables));
                 var application = application(provider); var client = new LiveClient(application)) {
                var runner = application.getBean(ImportCycleRunner.class);
                assertThat(runner.runCycle().outcomes()).allSatisfy(outcome -> assertThat(outcome.failure()).isNull());
                var request = GetLineRoutesRequest.newBuilder().setLineNumber("198").build();
                var result = client.stub().getLineRoutes(request);
                assertThat(result.getDirectionsList()).hasSize(2);
                assertThat(result.getDirections(0).getTripsCount()).isEqualTo(6);
                assertThat(result.getDirections(1).getTripsCount()).isEqualTo(3);
                assertThat(result.getDirections(0).getHeadsign()).isEqualTo("End");
                assertThat(result.getDirections(0).getStops(0).getStopKey()).isEqualTo("ur al. 29 listopada|01");
                assertThat(result.getDirections(0).getStops(1).getStopDesc()).isEmpty();
                var segments = result.getDirections(0).getSegmentsList();
                assertThat(segments).hasSize(2);
                assertThat(segments.get(0).getPointsList().getLast()).isEqualTo(segments.get(1).getPointsList().getFirst());
                tables.put("routes.txt", "route_id,route_short_name\nR,199\n");
                provider.set("mobilis", GtfsFixtures.zip(tables));
                assertThat(runner.runCycle().outcomes()).allSatisfy(outcome -> assertThat(outcome.failure()).isNull());
                assertThat(client.stub().getLineRoutes(request).getDirections(0).getTripsCount()).isEqualTo(4);
                assertThat(client.stub().getLineRoutes(request.toBuilder().setLineNumber("199").build())
                        .getDirections(0).getTripsCount()).isEqualTo(2);
                assertThat(client.stub().getLineRoutes(request.toBuilder().setLineNumber("999").build()).getDirectionsList()).isEmpty();
                assertThatThrownBy(() -> client.anonymous().getLineRoutes(request)).isInstanceOfSatisfying(StatusRuntimeException.class,
                        failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED));
            }
        });
    }

    @Test
    void startsWithDefaultSchedulersAndAutomaticallyImportsConfiguredSources() throws Exception {
        byte[] zip = GtfsFixtures.valid("25:30:00");
        String hash = GtfsFixtures.hash(zip);
        try (var provider = new FixtureProvider(zip);
                var application = application(provider, true); var client = new LiveClient(application)) {
            await().atMost(Duration.ofSeconds(20)).ignoreException(StatusRuntimeException.class).untilAsserted(() -> {
                for (String source : SOURCES) {
                    assertThat(client.stub().getCurrentHash(currentRequest(source)).getHash()).isEqualTo(hash);
                    assertThat(client.stub().getTripContext(tripRequest(hash, source)).getTripId())
                            .isEqualTo("krakow:" + source + ":001");
                }
            });
            assertThatThrownBy(() -> client.stub().getTripContext(GetTripContextRequest.newBuilder()
                    .setHash(hash).setTripId("krakow:mpk:bad\0id").build()))
                    .isInstanceOfSatisfying(StatusRuntimeException.class,
                            failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
            assertThatThrownBy(() -> client.stub().getShape(GetShapeRequest.newBuilder()
                    .setHash(hash).setShapeId("krakow:mpk:bad\0id").build()))
                    .isInstanceOfSatisfying(StatusRuntimeException.class,
                            failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
            assertShape(client, hash);
        }
        assertDownloadsRemoved();
    }

    @Test
    void importsOverHttpAndServesAuthenticatedGrpcAfterRestart() throws Exception {
        byte[] zip = GtfsFixtures.valid("25:30:00");
        String hash = GtfsFixtures.hash(zip);
        try (var provider = new FixtureProvider(zip)) {
            try (var application = application(provider); var client = new LiveClient(application)) {
                assertThatThrownBy(() -> client.anonymous().getCurrentHash(currentRequest("mpk")))
                        .isInstanceOfSatisfying(StatusRuntimeException.class,
                                failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED));

                var result = application.getBean(ImportCycleRunner.class).runCycle();
                assertThat(result.outcomes()).hasSize(3).allSatisfy(outcome -> {
                    assertThat(outcome.failure()).isNull();
                    assertThat(outcome.publication()).isEqualTo(PublicationOutcome.PUBLISHED);
                });
                for (String source : SOURCES) {
                    assertThat(client.stub().getCurrentHash(currentRequest(source)).getHash()).isEqualTo(hash);
                    assertThat(client.stub().getTripContext(tripRequest(hash, source)).getTripId())
                            .isEqualTo("krakow:" + source + ":001");
                }
                GetTripContextResponse trip = client.stub().getTripContext(tripRequest(hash, "mpk"));
                assertThat(trip.getRouteId()).isEqualTo("krakow:mpk:R01");
                assertThat(trip.getStops(0).getStopName()).isEqualTo("Zażółć, gęślą");
                assertThat(trip.getStopsList()).extracting(stop -> stop.getStopSequence()).containsExactly(1, 3, 8);
                assertThat(trip.getStops(1).getArrivalSeconds()).isEqualTo(91800);
                assertShape(client, hash);
            }
            try (var application = application(provider); var client = new LiveClient(application)) {
                assertThat(client.stub().getCurrentHash(currentRequest("mpk")).getHash()).isEqualTo(hash);
                assertThat(client.stub().getTripContext(tripRequest(hash, "mpk")).getStops(1).getArrivalSeconds())
                        .isEqualTo(91800);
                assertThat(application.getBean(ImportCycleRunner.class).runCycle().outcomes())
                        .hasSize(3).allSatisfy(outcome ->
                                assertThat(outcome.publication()).isEqualTo(PublicationOutcome.UNCHANGED));
            }
        }
        assertThat(Files.readAllBytes(temporary.resolve("archives").resolve(hash + ".zip"))).isEqualTo(zip);
        assertDownloadsRemoved();
    }

    @Test
    void rejectedSourceUpdateKeepsPublishedDataWhileOtherSourcesAdvance() throws Exception {
        byte[] first = GtfsFixtures.valid("25:30:00");
        byte[] changed = GtfsFixtures.valid("25:29:00");
        byte[] invalid = GtfsFixtures.invalidReference();
        String oldHash = GtfsFixtures.hash(first);
        try (var provider = new FixtureProvider(first);
                var application = application(provider); var client = new LiveClient(application)) {
            var runner = application.getBean(ImportCycleRunner.class);
            assertThat(runner.runCycle().allOk()).isTrue();
            provider.set("mpk", invalid);
            provider.set("mobilis", changed);

            var result = runner.runCycle();

            assertThat(result.allOk()).isFalse();
            assertThat(result.outcomes().get(0).failure().kind()).isEqualTo(ImportFailure.Kind.VALIDATION);
            assertThat(result.outcomes().get(1).publication()).isEqualTo(PublicationOutcome.PUBLISHED);
            assertThat(result.outcomes().get(2).publication()).isEqualTo(PublicationOutcome.UNCHANGED);
            assertThat(client.stub().getCurrentHash(currentRequest("mpk")).getHash()).isEqualTo(oldHash);
            assertThat(client.stub().getTripContext(tripRequest(oldHash, "mpk")).getStops(1).getArrivalSeconds())
                    .isEqualTo(91800);
            assertThat(client.stub().getCurrentHash(currentRequest("mobilis")).getHash()).isEqualTo(GtfsFixtures.hash(changed));
            assertThat(client.stub().getCurrentHash(currentRequest("tram")).getHash()).isEqualTo(oldHash);
            assertThat(temporary.resolve("archives").resolve(GtfsFixtures.hash(invalid) + ".zip")).isRegularFile();
        }
        assertDownloadsRemoved();
    }

    @Test
    void oversizedCalendarKeepsThePreviousVersion() throws Exception {
        byte[] first = GtfsFixtures.valid("25:30:00");
        var tables = GtfsFixtures.tables("25:29:00");
        tables.put("calendar.txt", "0".repeat(1_048_577));
        String oldHash = GtfsFixtures.hash(first);
        try (var provider = new FixtureProvider(first);
                var application = application(provider); var client = new LiveClient(application)) {
            var runner = application.getBean(ImportCycleRunner.class);
            assertThat(runner.runCycle().allOk()).isTrue();
            provider.set("mpk", GtfsFixtures.zip(tables));

            var result = runner.runCycle();

            assertThat(result.outcomes().get(0).failure()).isNotNull();
            assertThat(result.outcomes().get(0).failure().kind()).isEqualTo(ImportFailure.Kind.VALIDATION);
            assertThat(result.outcomes().get(0).failure()).hasMessageContaining("calendar.txt");
            assertThat(client.stub().getCurrentHash(currentRequest("mpk")).getHash()).isEqualTo(oldHash);
            assertThat(client.stub().getTripContext(tripRequest(oldHash, "mpk")).getStops(1).getArrivalSeconds())
                    .isEqualTo(91800);
        }
        assertDownloadsRemoved();
    }

    @Test
    void emptyDownloadKeepsPublishedDataAndArchiveWhileOtherFeedsAdvance() throws Exception {
        byte[] first = GtfsFixtures.valid("25:30:00");
        byte[] changed = GtfsFixtures.valid("25:29:00");
        String oldHash = GtfsFixtures.hash(first);
        try (var provider = new FixtureProvider(first);
                var application = application(provider); var client = new LiveClient(application)) {
            var runner = application.getBean(ImportCycleRunner.class);
            assertThat(runner.runCycle().allOk()).isTrue();
            provider.set("mpk", new byte[0]);
            provider.set("mobilis", changed);

            var outcomes = runner.runCycle().outcomes();

            assertThat(outcomes.get(0).failure().kind()).isEqualTo(ImportFailure.Kind.DOWNLOAD);
            assertThat(outcomes.get(1).publication()).isEqualTo(PublicationOutcome.PUBLISHED);
            assertThat(outcomes.get(2).publication()).isEqualTo(PublicationOutcome.UNCHANGED);
            assertThat(client.stub().getCurrentHash(currentRequest("mpk")).getHash()).isEqualTo(oldHash);
            assertThat(client.stub().getTripContext(tripRequest(oldHash, "mpk")).getStops(1).getArrivalSeconds())
                    .isEqualTo(91800);
            assertThat(client.stub().getCurrentHash(currentRequest("mobilis")).getHash()).isEqualTo(GtfsFixtures.hash(changed));
            assertArchiveHoldsOnly(first, changed);
        }
        assertDownloadsRemoved();
    }

    @Test
    void publishesAScheduleWithADayWithoutTrips() throws Exception {
        var tables = GtfsFixtures.tables("25:29:00");
        tables.put("calendar_dates.txt", "service_id,date,exception_type\n"
                + "weekday,20261224,1\nweekday,20261225,2\nweekday,20261226,1\n");
        byte[] holiday = GtfsFixtures.zip(tables);
        try (var provider = new FixtureProvider(GtfsFixtures.valid("25:30:00"));
                var application = application(provider); var client = new LiveClient(application)) {
            var runner = application.getBean(ImportCycleRunner.class);
            assertThat(runner.runCycle().allOk()).isTrue();
            provider.set("mpk", holiday);

            assertThat(runner.runCycle().outcomes().getFirst().publication()).isEqualTo(PublicationOutcome.PUBLISHED);

            assertThat(client.stub().getCurrentHash(currentRequest("mpk")).getHash()).isEqualTo(GtfsFixtures.hash(holiday));
            var current = currentVersion(client, "mpk");
            assertThat(current.getState()).isEqualTo(ProjectionState.PROJECTION_STATE_READY);
            assertThat(current.getDaysList())
                    .containsExactly(day("2026-12-24", 1), day("2026-12-25", 0), day("2026-12-26", 1));
        }
    }

    @Test
    void tooLongCalendarDisablesOnlyItsOwnFeedForThePlanner() throws Exception {
        byte[] ready = GtfsFixtures.zip(GtfsFixtures.tablesWithCalendar("25:30:00"));
        var tables = GtfsFixtures.tables("25:30:00");
        LocalDate firstDay = LocalDate.of(2026, 1, 1);
        tables.put("calendar_dates.txt", "service_id,date,exception_type\nweekday,"
                + firstDay.format(DateTimeFormatter.BASIC_ISO_DATE) + ",1\nweekday,"
                + firstDay.plusDays(800).format(DateTimeFormatter.BASIC_ISO_DATE) + ",1\n");
        byte[] tooLong = GtfsFixtures.zip(tables);
        try (var provider = new FixtureProvider(ready);
                var application = application(provider); var client = new LiveClient(application)) {
            provider.set("mpk", tooLong);
            assertThat(application.getBean(ImportCycleRunner.class).runCycle().allOk()).isTrue();

            assertThat(currentVersion(client, "mpk").getState()).isEqualTo(ProjectionState.PROJECTION_STATE_NO_CALENDAR);
            assertThat(currentVersion(client, "mpk").getCalendarIssue()).isEqualTo(CalendarIssue.CALENDAR_ISSUE_RANGE_TOO_LONG);
            assertRefused(() -> client.stub().getScheduleCatalog(catalogRequest(GtfsFixtures.hash(tooLong), "mpk")),
                    Status.Code.FAILED_PRECONDITION, "CALENDAR_UNAVAILABLE");
            for (String source : List.of("mobilis", "tram")) {
                assertThat(currentVersion(client, source).getState()).isEqualTo(ProjectionState.PROJECTION_STATE_READY);
                assertThat(client.stub().getScheduleCatalog(catalogRequest(GtfsFixtures.hash(ready), source))
                        .getServicesList()).hasSize(1);
            }
            for (String source : SOURCES) {
                String hash = GtfsFixtures.hash(source.equals("mpk") ? tooLong : ready);
                assertThat(client.stub().getTripContext(tripRequest(hash, source)).getStopsCount()).isEqualTo(3);
            }
        }
    }

    @Test
    void preservesAbsentFieldsThroughCsvStorageAndGrpcWithoutLosingShapePoints() throws Exception {
        var tables = GtfsFixtures.tables("25:30:00");
        tables.put("trips.txt", "trip_id,route_id,service_id,direction_id,trip_headsign,shape_id\n001,R01,weekday\n");
        tables.put("stops.txt", tables.get("stops.txt").replace("50.1,19.9", ","));
        byte[] zip = GtfsFixtures.zip(tables);
        String hash = GtfsFixtures.hash(zip);
        try (var provider = new FixtureProvider(zip);
                var application = application(provider); var client = new LiveClient(application)) {
            assertThat(application.getBean(ImportCycleRunner.class).runCycle().allOk()).isTrue();

            GetTripContextResponse trip = client.stub().getTripContext(tripRequest(hash, "mpk"));

            assertThat(trip.hasDirectionId()).isFalse();
            assertThat(trip.hasHeadsign()).isFalse();
            assertThat(trip.hasShapeId()).isFalse();
            assertThat(trip.getStopsCount()).isEqualTo(3);
            assertThat(trip.getStops(0).hasLatitude()).isFalse();
            assertThat(trip.getStops(0).hasLongitude()).isFalse();
            assertThat(client.stub().getLineRoutes(GetLineRoutesRequest.newBuilder()
                    .setLineNumber("001").build()).getDirectionsList()).isEmpty();
            assertShape(client, hash);
        }
        assertDownloadsRemoved();
    }

    @Test
    void servesVersionsCatalogAndPatternsOverAuthenticatedGrpc() throws Exception {
        byte[] withoutCalendar = GtfsFixtures.valid("25:30:00");
        var tables = GtfsFixtures.tablesWithCalendar("25:30:00");
        tables.put("calendar.txt", tables.get("calendar.txt") + "idle,0,0,0,0,0,0,1,20261005,20261011\n");
        byte[] ready = GtfsFixtures.zip(tables);
        String hash = GtfsFixtures.hash(ready);
        String otherHash = GtfsFixtures.hash(withoutCalendar);
        try (var provider = new FixtureProvider(withoutCalendar);
                var application = application(provider); var client = new LiveClient(application)) {
            provider.set("mpk", ready);
            assertThat(application.getBean(ImportCycleRunner.class).runCycle().allOk()).isTrue();
            outdate("tram");

            assertVersions(client, hash, otherHash);
            assertCatalog(client, hash);
            assertPatterns(client, hash);
            assertRefused(() -> client.stub().getScheduleCatalog(catalogRequest(otherHash, "mobilis")),
                    Status.Code.FAILED_PRECONDITION, "CALENDAR_UNAVAILABLE");
            assertRefused(() -> client.stub().getLinePatterns(patternsRequest(otherHash, "tram")),
                    Status.Code.FAILED_PRECONDITION, "PROJECTION_NOT_READY");
        }
    }

    @Test
    void rejectsEveryProjectionMethodWithoutAToken() throws Exception {
        try (var provider = new FixtureProvider(GtfsFixtures.valid("25:30:00"));
                var application = application(provider); var client = new LiveClient(application);
                var blocker = POSTGRES.dataSource().getConnection(); var sql = blocker.createStatement()) {
            assertThat(application.getBean(ImportCycleRunner.class).runCycle().allOk()).isTrue();
            blocker.setAutoCommit(false);
            sql.execute(BLOCK_SCHEDULE_DAYS_SQL);
            var held = List.of(listVersionsInBackground(client), listVersionsInBackground(client));
            await().atMost(Duration.ofSeconds(4)).untilAsserted(() -> assertThat(blockedReads()).isEqualTo(2));

            for (var call : PROJECTION_CALLS) {
                assertThatThrownBy(() -> call.accept(client.anonymous())).isInstanceOfSatisfying(StatusRuntimeException.class,
                        failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED));
                assertRefused(() -> call.accept(client.stub()),
                        Status.Code.RESOURCE_EXHAUSTED, "CONCURRENCY_LIMIT_REACHED");
            }
            assertThat(blockedReads()).isEqualTo(2);
            assertThat(client.stub().getCurrentHash(currentRequest("mpk")).hasHash()).isTrue();

            blocker.rollback();
            for (var versions : held) assertThat(versions.get(5, TimeUnit.SECONDS).getVersionsCount()).isEqualTo(3);
        }
    }

    private static void assertVersions(LiveClient client, String readyHash, String otherHash) {
        var versions = client.stub().listScheduleVersions(ListScheduleVersionsRequest.getDefaultInstance())
                .getVersionsList();
        assertThat(versions).extracting(version -> version.getFeedId().getSourceId())
                .containsExactly("mobilis", "mpk", "tram");
        assertThat(versions).extracting(ScheduleVersion::getHash).containsExactly(otherHash, readyHash, otherHash);
        assertThat(versions).extracting(ScheduleVersion::getState).containsExactly(
                ProjectionState.PROJECTION_STATE_NO_CALENDAR, ProjectionState.PROJECTION_STATE_READY,
                ProjectionState.PROJECTION_STATE_NOT_READY);
        assertThat(versions.get(0).getCalendarIssue()).isEqualTo(CalendarIssue.CALENDAR_ISSUE_MISSING_FILES);
        assertThat(versions.get(0).getDaysList()).isEmpty();
        assertThat(versions.get(1).hasCalendarIssue()).isFalse();
        assertThat(versions.get(1).getDaysList()).containsExactly(day("2026-10-05", 1), day("2026-10-06", 1),
                day("2026-10-07", 0), day("2026-10-08", 1), day("2026-10-09", 1), day("2026-10-10", 1),
                day("2026-10-11", 0));
        assertThat(versions.get(2).hasCalendarIssue()).isFalse();
        assertThat(versions.get(2).getDaysList()).isEmpty();
    }

    private static void assertCatalog(LiveClient client, String hash) {
        var catalog = client.stub().getScheduleCatalog(catalogRequest(hash, "mpk"));
        assertThat(catalog.getHash()).isEqualTo(hash);
        assertThat(catalog.getLinesList()).containsExactly(
                CatalogLine.newBuilder().setRouteId("krakow:mpk:R01").setLineNumber("001").build());
        assertThat(catalog.getStopsList()).extracting(CatalogStop::getStopName)
                .containsExactly("Zażółć, gęślą", "Second");
        assertThat(catalog.getServicesList()).containsExactly(
                CatalogService.newBuilder().setServiceId("idle").addDates("2026-10-11").build(),
                CatalogService.newBuilder().setServiceId("weekday").addAllDates(List.of("2026-10-05", "2026-10-06",
                        "2026-10-08", "2026-10-09", "2026-10-10")).build());
    }

    private static void assertPatterns(LiveClient client, String hash) {
        var request = patternsRequest(hash, "mpk");
        var everyService = client.stub().getLinePatterns(request);
        assertThat(everyService.getPatternsList()).singleElement().satisfies(pattern -> {
            assertThat(pattern.getStopsList()).extracting(stop -> stop.getStopSequence()).containsExactly(1, 3, 8);
            assertThat(pattern.getHeadsign()).isEqualTo("Kierunek \"A\"");
            assertThat(pattern.getTripsList()).containsExactly(PatternTrip.newBuilder()
                    .setTripId("krakow:mpk:001").setServiceId("weekday").addAllArrivalSeconds(List.of(0, 91800, 93600))
                    .addAllDepartureSeconds(List.of(60, 91860, 93600)).build());
        });
        assertThat(client.stub().getLinePatterns(request.toBuilder().addServiceIds("weekday").build()))
                .isEqualTo(everyService);
        assertThat(client.stub().getLinePatterns(request.toBuilder().addServiceIds("idle").build())
                .getPatternsList()).isEmpty();
    }

    private static ScheduleVersion currentVersion(LiveClient client, String source) {
        return client.stub().listScheduleVersions(ListScheduleVersionsRequest.getDefaultInstance()).getVersionsList()
                .stream().filter(version -> version.getFeedId().equals(feed(source)) && !version.hasAvailableUntil())
                .findFirst().orElseThrow();
    }

    private void assertArchiveHoldsOnly(byte[]... zips) throws IOException {
        try (var files = Files.list(temporary.resolve("archives"))) {
            assertThat(files.map(path -> path.getFileName().toString())).containsExactlyInAnyOrderElementsOf(
                    Stream.of(zips).map(zip -> GtfsFixtures.hash(zip) + ".zip").toList());
        }
    }

    private static void assertRefused(ThrowingCallable call, Status.Code status, String errorCode) {
        assertThatThrownBy(call).isInstanceOfSatisfying(StatusRuntimeException.class, failure -> {
            assertThat(failure.getStatus().getCode()).isEqualTo(status);
            assertThat(failure.getTrailers().get(Metadata.Key.of("schedule-error-code", Metadata.ASCII_STRING_MARSHALLER)))
                    .isEqualTo(errorCode);
        });
    }

    private static CompletableFuture<ListScheduleVersionsResponse> listVersionsInBackground(LiveClient client) {
        return CompletableFuture.supplyAsync(
                () -> client.stub().listScheduleVersions(ListScheduleVersionsRequest.getDefaultInstance()));
    }

    private static int blockedReads() throws SQLException {
        try (var connection = POSTGRES.dataSource().getConnection();
                var statement = connection.prepareStatement(BLOCKED_READS_SQL); var rows = statement.executeQuery()) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private static void outdate(String source) throws SQLException {
        try (var connection = POSTGRES.dataSource().getConnection();
                var statement = connection.prepareStatement(OUTDATE_VERSION_SQL)) {
            statement.setString(1, source);
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }

    private void assertShape(LiveClient client, String hash) {
        var shape = client.stub().getShape(GetShapeRequest.newBuilder().setHash(hash)
                .setShapeId("krakow:mpk:0007").build());
        assertThat(shape.getPointsList()).extracting(ShapePoint::getSequence).containsExactly(1, 1, 3);
        assertThat(shape.getPoints(0).getLatitude()).isEqualTo(50.1);
    }

    private void assertDownloadsRemoved() throws IOException {
        try (var files = Files.walk(temporary.resolve("downloads"))) {
            assertThat(files.filter(path -> path.getFileName().toString().endsWith(".zip"))).isEmpty();
        }
    }

    private ConfigurableApplicationContext application(FixtureProvider provider) {
        return application(provider, false);
    }

    private ConfigurableApplicationContext application(FixtureProvider provider, boolean jobsEnabled) {
        return new LiveScheduleApplication(POSTGRES.getJdbcUrl(), RUNTIME_USER, RUNTIME_PASSWORD, temporary)
                .start(provider, jobsEnabled);
    }

    private static GetCurrentHashRequest currentRequest(String source) {
        return GetCurrentHashRequest.newBuilder().setFeedId(feed(source)).build();
    }

    private static GetTripContextRequest tripRequest(String hash, String source) {
        return GetTripContextRequest.newBuilder().setHash(hash).setTripId("krakow:" + source + ":001").build();
    }

    private static GetScheduleCatalogRequest catalogRequest(String hash, String source) {
        return GetScheduleCatalogRequest.newBuilder().setFeedId(feed(source)).setHash(hash).build();
    }

    private static GetLinePatternsRequest patternsRequest(String hash, String source) {
        return GetLinePatternsRequest.newBuilder().setFeedId(feed(source)).setHash(hash)
                .setRouteId("krakow:" + source + ":R01").build();
    }

    private static FeedId feed(String source) {
        return FeedId.newBuilder().setCityId("krakow").setSourceId(source).build();
    }

    private static ServiceDay day(String date, int tripsCount) {
        return ServiceDay.newBuilder().setDate(date).setTripsCount(tripsCount).build();
    }
}
