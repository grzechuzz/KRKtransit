package pl.krktransit.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import pl.krktransit.schedule.bootstrap.MigrationCommand;
import pl.krktransit.schedule.contracts.v1.CatalogLine;
import pl.krktransit.schedule.contracts.v1.CatalogService;
import pl.krktransit.schedule.contracts.v1.FeedId;
import pl.krktransit.schedule.contracts.v1.GetCurrentHashRequest;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsRequest;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogRequest;
import pl.krktransit.schedule.contracts.v1.GetTripContextRequest;
import pl.krktransit.schedule.support.GtfsFixtures;
import pl.krktransit.schedule.support.LiveScheduleApplication;
import pl.krktransit.schedule.support.LiveScheduleApplication.FixtureProvider;
import pl.krktransit.schedule.support.LiveScheduleApplication.LiveClient;
import pl.krktransit.schedule.support.SchedulePostgresContainer;

@Testcontainers
@Timeout(60)
class ScheduleHostileInputIT {
    private static final String RESET_SCHEDULE_SQL = "TRUNCATE TABLE gtfs_schedule.feeds CASCADE";
    private static final String ROW_COUNTS_SQL = """
            SELECT 'feeds', count(*) FROM gtfs_schedule.feeds
            UNION ALL SELECT 'schedule_versions', count(*) FROM gtfs_schedule.schedule_versions
            UNION ALL SELECT 'routes', count(*) FROM gtfs_schedule.routes
            UNION ALL SELECT 'stops', count(*) FROM gtfs_schedule.stops
            UNION ALL SELECT 'trips', count(*) FROM gtfs_schedule.trips
            UNION ALL SELECT 'stop_times', count(*) FROM gtfs_schedule.stop_times
            UNION ALL SELECT 'shape_points', count(*) FROM gtfs_schedule.shape_points
            UNION ALL SELECT 'service_days', count(*) FROM gtfs_schedule.service_days
            UNION ALL SELECT 'schedule_days', count(*) FROM gtfs_schedule.schedule_days
            UNION ALL SELECT 'flyway_schema_history', count(*) FROM gtfs_schedule.flyway_schema_history
            """;
    private static final List<String> HOSTILE_VALUES = List.of(
            "\"quoted\"; 'single', comma", "'); DROP TABLE gtfs_schedule.trips; --", "' OR '1'='1", "{weekday}",
            "tab\tnew\nline\r\nend", "\\N", "\\.", "before\n\\.\nafter", "control\u0001\u001b[31m\u007f");

    @Container
    private static final SchedulePostgresContainer POSTGRES = new SchedulePostgresContainer();
    @TempDir Path temporary;

    @BeforeAll
    static void migrateOwnedDatabase() {
        MigrationCommand.migrate(POSTGRES.dataSource());
    }

    @BeforeEach
    void resetOwnedDatabase() throws SQLException {
        try (var connection = POSTGRES.dataSource().getConnection(); var sql = connection.createStatement()) {
            sql.execute(RESET_SCHEDULE_SQL);
        }
    }

    @Test
    void hostileFeedValuesAreStoredAndReturnedLiterally() throws Exception {
        var tables = hostileTables();
        byte[] zip = GtfsFixtures.zip(tables);
        String hash = GtfsFixtures.hash(zip);
        tables.put("trips.txt", tables.get("trips.txt") + "nul," + quoted(HOSTILE_VALUES.getFirst()) + ",weekday,0,a\0b,0007\n");
        try (var provider = new FixtureProvider(zip);
                var application = application(provider, temporary); var client = new LiveClient(application)) {
            var runner = application.getBean(ImportCycleRunner.class);
            assertThat(runner.runCycle().allOk()).isTrue();

            var catalog = client.stub().getScheduleCatalog(catalogRequest(feed("mpk"), hash));
            assertThat(catalog.getLinesList()).extracting(CatalogLine::getRouteId).containsExactlyInAnyOrderElementsOf(
                    HOSTILE_VALUES.stream().map(value -> "krakow:mpk:" + value).toList());
            assertThat(catalog.getServicesList()).extracting(CatalogService::getServiceId)
                    .containsExactlyInAnyOrderElementsOf(HOSTILE_VALUES);
            for (int index = 0; index < HOSTILE_VALUES.size(); index++) {
                assertReturnedLiterally(client, hash, "krakow:mpk:trip" + index, HOSTILE_VALUES.get(index));
            }

            provider.set("mpk", GtfsFixtures.zip(tables));
            assertThat(runner.runCycle().outcomes().getFirst().failure()).isInstanceOfSatisfying(ImportFailure.class,
                    failure -> assertThat(failure.kind()).isEqualTo(ImportFailure.Kind.VALIDATION));
            assertThat(client.stub().getCurrentHash(GetCurrentHashRequest.newBuilder().setFeedId(feed("mpk")).build())
                    .getHash()).isEqualTo(hash);
            assertThat(client.stub().getScheduleCatalog(catalogRequest(feed("mpk"), hash))).isEqualTo(catalog);
        }
    }

    @Test
    void hostileGrpcValuesAreRejectedOrMatchNothing() throws Exception {
        byte[] zip = GtfsFixtures.zip(GtfsFixtures.tablesWithCalendar("25:30:00"));
        String hash = GtfsFixtures.hash(zip);
        try (var provider = new FixtureProvider(zip);
                var application = application(provider, temporary); var client = new LiveClient(application)) {
            assertThat(application.getBean(ImportCycleRunner.class).runCycle().allOk()).isTrue();
            var rows = rowCounts();
            var valid = patternsRequest(feed("mpk"), hash, "krakow:mpk:R01");
            assertThat(client.stub().getLinePatterns(valid).getPatternsList()).hasSize(1);

            for (String value : HOSTILE_VALUES) {
                assertFeedAndHashRejected(client, hash, value);
                assertRefused(() -> client.stub().getLinePatterns(patternsRequest(feed("mpk"), hash, value)),
                        Status.Code.NOT_FOUND, "ENTITY_NOT_FOUND", value);
                assertThat(client.stub().getLinePatterns(valid.toBuilder().addServiceIds(value).build())
                        .getPatternsList()).isEmpty();
            }
            assertFeedAndHashRejected(client, hash, "nul\0");
            assertRefused(() -> client.stub().getLinePatterns(patternsRequest(feed("mpk"), hash, "nul\0")),
                    Status.Code.INVALID_ARGUMENT, "INVALID_ARGUMENT", "nul\0");
            assertRefused(() -> client.stub().getLinePatterns(valid.toBuilder().addServiceIds("nul\0").build()),
                    Status.Code.INVALID_ARGUMENT, "INVALID_ARGUMENT", "nul\0");

            assertThat(rowCounts()).isEqualTo(rows).hasSize(10).containsEntry("trips", 3L);
            assertThat(client.stub().getLinePatterns(valid).getPatternsList()).hasSize(1);
        }
    }

    @Test
    void parentPathsInZipEntriesNeverCreateFiles() throws Exception {
        String filename = "outside-" + UUID.randomUUID() + ".txt";
        Path directory = temporary.resolve("one").resolve("two").resolve("application");
        var escaping = new ArrayList<>(List.of(filename, "..\\" + filename, temporary.resolve(filename).toString()));
        for (int depth = 1; depth <= 5; depth++) escaping.add("../".repeat(depth) + filename);
        var tables = GtfsFixtures.tables("25:30:00");
        for (String entry : escaping) tables.put(entry, "must stay packed");
        byte[] zip = GtfsFixtures.zip(tables);
        try (var provider = new FixtureProvider(zip); var application = application(provider, directory)) {
            assertThat(application.getBean(ImportCycleRunner.class).runCycle().allOk()).isTrue();
        }

        try (var files = Files.walk(temporary)) {
            assertThat(files.filter(Files::isRegularFile)).containsExactlyInAnyOrder(
                    directory.resolve("archives").resolve(GtfsFixtures.hash(zip) + ".zip"),
                    directory.resolve("downloads").resolve("krktransit-schedule-downloads").resolve(".lock"));
        }
        assertThat(escaping).allSatisfy(entry -> assertThat(Path.of("").toAbsolutePath().resolve(entry)).doesNotExist());
    }

    private static Map<String, String> hostileTables() {
        var tables = GtfsFixtures.tables("25:30:00");
        var routes = new StringBuilder("route_id,route_short_name\n");
        var trips = new StringBuilder("trip_id,route_id,service_id,direction_id,trip_headsign,shape_id\n");
        var stopTimes = new StringBuilder("trip_id,stop_sequence,stop_id,arrival_time,departure_time\n");
        var dates = new StringBuilder("service_id,date,exception_type\n");
        for (int index = 0; index < HOSTILE_VALUES.size(); index++) {
            String value = quoted(HOSTILE_VALUES.get(index));
            routes.append(value).append(",L").append(index).append('\n');
            trips.append("trip").append(index).append(',').append(value).append(',').append(value).append(",0,")
                    .append(value).append(",0007\n");
            stopTimes.append("trip").append(index).append(",1,S01,08:00:00,08:00:00\n");
            dates.append(value).append(",20261005,1\n");
        }
        tables.put("routes.txt", routes.toString());
        tables.put("trips.txt", trips.toString());
        tables.put("stop_times.txt", stopTimes.toString());
        tables.put("calendar_dates.txt", dates.toString());
        return tables;
    }

    private static String quoted(String value) {
        return '"' + value.replace("\"", "\"\"") + '"';
    }

    private static void assertReturnedLiterally(LiveClient client, String hash, String tripId, String value) {
        var request = patternsRequest(feed("mpk"), hash, "krakow:mpk:" + value).toBuilder().addServiceIds(value).build();
        assertThat(client.stub().getLinePatterns(request).getPatternsList()).singleElement().satisfies(pattern -> {
            assertThat(pattern.getHeadsign()).isEqualTo(value);
            assertThat(pattern.getTripsList()).singleElement().satisfies(trip -> {
                assertThat(trip.getTripId()).isEqualTo(tripId);
                assertThat(trip.getServiceId()).isEqualTo(value);
            });
        });
        var trip = client.stub().getTripContext(
                GetTripContextRequest.newBuilder().setHash(hash).setTripId(tripId).build());
        assertThat(trip.getRouteId()).isEqualTo("krakow:mpk:" + value);
        assertThat(trip.getHeadsign()).isEqualTo(value);
    }

    private static void assertFeedAndHashRejected(LiveClient client, String hash, String value) {
        var stub = client.stub();
        var hostileFeed = FeedId.newBuilder().setCityId("krakow").setSourceId(value).build();
        for (ThrowingCallable call : List.<ThrowingCallable>of(
                () -> stub.getScheduleCatalog(catalogRequest(hostileFeed, hash)),
                () -> stub.getLinePatterns(patternsRequest(hostileFeed, hash, "krakow:mpk:R01")),
                () -> stub.getScheduleCatalog(catalogRequest(feed("mpk"), value)),
                () -> stub.getLinePatterns(patternsRequest(feed("mpk"), value, "krakow:mpk:R01")))) {
            assertRefused(call, Status.Code.INVALID_ARGUMENT, "INVALID_ARGUMENT", value);
        }
    }

    private static void assertRefused(ThrowingCallable call, Status.Code status, String errorCode, String value) {
        assertThatThrownBy(call).isInstanceOfSatisfying(StatusRuntimeException.class, failure -> {
            assertThat(failure.getStatus().getCode()).isEqualTo(status);
            assertThat(failure.getTrailers().get(Metadata.Key.of("schedule-error-code", Metadata.ASCII_STRING_MARSHALLER)))
                    .isEqualTo(errorCode);
            assertThat(failure.getStatus().getDescription()).isNotBlank().doesNotContain(value)
                    .doesNotContainIgnoringCase("select ", "gtfs_schedule", "sqlstate", "syntax error");
        });
    }

    private static Map<String, Long> rowCounts() throws SQLException {
        try (var connection = POSTGRES.dataSource().getConnection();
                var statement = connection.prepareStatement(ROW_COUNTS_SQL); var result = statement.executeQuery()) {
            var counts = new LinkedHashMap<String, Long>();
            while (result.next()) counts.put(result.getString(1), result.getLong(2));
            return counts;
        }
    }

    private static ConfigurableApplicationContext application(FixtureProvider provider, Path directory) {
        return new LiveScheduleApplication(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(),
                directory).start(provider, false);
    }

    private static GetScheduleCatalogRequest catalogRequest(FeedId feed, String hash) {
        return GetScheduleCatalogRequest.newBuilder().setFeedId(feed).setHash(hash).build();
    }

    private static GetLinePatternsRequest patternsRequest(FeedId feed, String hash, String routeId) {
        return GetLinePatternsRequest.newBuilder().setFeedId(feed).setHash(hash).setRouteId(routeId).build();
    }

    private static FeedId feed(String source) {
        return FeedId.newBuilder().setCityId("krakow").setSourceId(source).build();
    }
}
