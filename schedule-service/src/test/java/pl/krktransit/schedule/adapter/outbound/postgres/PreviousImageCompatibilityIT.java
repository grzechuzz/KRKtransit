package pl.krktransit.schedule.adapter.outbound.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static pl.krktransit.schedule.support.LiveScheduleApplication.SOURCES;

import com.google.protobuf.MessageLite;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import pl.krktransit.schedule.adapter.inbound.scheduling.CycleResult;
import pl.krktransit.schedule.adapter.inbound.scheduling.ImportCycleRunner;
import pl.krktransit.schedule.adapter.outbound.gtfscsv.StreamingGtfsParser;
import pl.krktransit.schedule.application.importing.OutdatedVersion;
import pl.krktransit.schedule.application.importing.PublicationOutcome;
import pl.krktransit.schedule.bootstrap.MigrationCommand;
import pl.krktransit.schedule.contracts.v1.GetCurrentHashRequest;
import pl.krktransit.schedule.contracts.v1.GetLineRoutesRequest;
import pl.krktransit.schedule.contracts.v1.GetShapeRequest;
import pl.krktransit.schedule.contracts.v1.GetTripContextRequest;
import pl.krktransit.schedule.contracts.v1.ListScheduleVersionsRequest;
import pl.krktransit.schedule.contracts.v1.ScheduleServiceGrpc.ScheduleServiceBlockingStub;
import pl.krktransit.schedule.contracts.v1.ScheduleVersion;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.lineroute.LineDirection;
import pl.krktransit.schedule.domain.lineroute.LineDirections;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;
import pl.krktransit.schedule.support.GtfsFixtures;
import pl.krktransit.schedule.support.LiveScheduleApplication;
import pl.krktransit.schedule.support.LiveScheduleApplication.FixtureProvider;
import pl.krktransit.schedule.support.LiveScheduleApplication.LiveClient;
import pl.krktransit.schedule.support.PreviousImageSchedule;
import pl.krktransit.schedule.support.SchedulePostgresContainer;

@Testcontainers
@Timeout(60)
class PreviousImageCompatibilityIT {
    private static final String RESET_SCHEDULE_SQL = "TRUNCATE TABLE gtfs_schedule.feeds CASCADE";
    private static final String DAYS_COUNT_SQL = "SELECT (SELECT count(*) FROM gtfs_schedule.service_days) "
            + "+ (SELECT count(*) FROM gtfs_schedule.schedule_days)";

    @Container
    private static final SchedulePostgresContainer POSTGRES = new SchedulePostgresContainer();
    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    private static final byte[] UNAVAILABLE = new byte[0];
    private static final byte[] FIRST = GtfsFixtures.zip(GtfsFixtures.tablesWithCalendar("25:30:00"));
    private static final byte[] SECOND = GtfsFixtures.zip(GtfsFixtures.tablesWithCalendar("25:29:00"));
    private static final byte[] THIRD = GtfsFixtures.zip(GtfsFixtures.tablesWithCalendar("25:28:00"));
    private static final int SERVICE_AND_SCHEDULE_DAYS = 5 + 7;
    private static DataSource source;
    private static PreviousImageSchedule previousImage;
    @TempDir Path temporary;

    @BeforeAll
    static void migrateOwnedDatabase() {
        source = POSTGRES.dataSource();
        MigrationCommand.migrate(source);
        previousImage = new PreviousImageSchedule(source, CopyCsvEncoder::encode);
    }

    @BeforeEach
    void resetOwnedDatabase() throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(RESET_SCHEDULE_SQL)) {
            statement.execute();
        }
    }

    @Test
    void previousImageImportsAndCleansAfterV3ThenBackfillCompletes() throws Exception {
        publishWithPreviousImage("mpk", FIRST, NOW.minus(Duration.ofHours(30)));
        publishWithPreviousImage("mpk", SECOND, NOW.minus(Duration.ofHours(26)));
        publishWithPreviousImage("mpk", THIRD, NOW.minus(Duration.ofHours(1)));
        assertThat(previousImage.purgeExpired(100, NOW)).isPositive();

        try (var provider = new FixtureProvider(UNAVAILABLE);
                var application = application(provider); var client = new LiveClient(application)) {
            var before = versions(client);
            assertThat(before).extracting(ScheduleVersion::getHash, ScheduleVersion::getProjectionFormat)
                    .containsExactly(tuple(GtfsFixtures.hash(THIRD), 0), tuple(GtfsFixtures.hash(SECOND), 0));

            runCycle(application);

            var after = versions(client);
            assertThat(after).extracting(ScheduleVersion::getHash, ScheduleVersion::getProjectionFormat)
                    .containsExactly(tuple(GtfsFixtures.hash(THIRD), 1), tuple(GtfsFixtures.hash(SECOND), 1));
            assertThat(after).extracting(ScheduleVersion::getPublishedAt, ScheduleVersion::getAvailableUntil)
                    .isEqualTo(before.stream().map(version -> tuple(
                            version.getPublishedAt(), version.getAvailableUntil())).toList());
            assertThat(after).allSatisfy(version -> assertThat(version.getDaysCount()).isEqualTo(7));
            assertThat(countDays()).isEqualTo(2 * SERVICE_AND_SCHEDULE_DAYS);

            publishWithPreviousImage("mpk", SECOND, NOW);
            assertThat(previousImage.purgeExpired(100, NOW.plus(Duration.ofHours(25)))).isPositive();

            assertThat(versions(client)).singleElement().satisfies(version -> {
                assertThat(version.getHash()).isEqualTo(GtfsFixtures.hash(SECOND));
                assertThat(version.getDaysList()).isEqualTo(after.getLast().getDaysList());
            });
            assertThat(countDays()).isEqualTo(SERVICE_AND_SCHEDULE_DAYS);
        }
    }

    @Test
    void existingFourMethodsAnswerTheSameBeforeAndAfterRebuild() throws Exception {
        var shared = GtfsFixtures.lineRoutes();
        byte[] bus = GtfsFixtures.zip(shared);
        shared.replaceAll((file, content) -> content.replace("19.0", "19.1"));
        byte[] otherBus = GtfsFixtures.zip(shared);
        publishWithPreviousImage("mpk", FIRST, NOW.minus(Duration.ofHours(3)));
        publishWithPreviousImage("mpk", bus, NOW.minus(Duration.ofHours(2)));
        publishWithPreviousImage("mobilis", otherBus, NOW.minus(Duration.ofHours(1)));
        publishWithPreviousImage("tram", THIRD, NOW);

        try (var provider = new FixtureProvider(bus);
                var application = application(provider); var client = new LiveClient(application)) {
            provider.set("mobilis", otherBus);
            provider.set("tram", THIRD);
            var before = answers(client, bus, otherBus);
            assertThat(versions(client)).hasSize(4).allSatisfy(
                    version -> assertThat(version.getProjectionFormat()).isZero());

            assertThat(runCycle(application).outcomes())
                    .allSatisfy(outcome -> assertThat(outcome.publication()).isEqualTo(PublicationOutcome.REBUILT));

            assertThat(versions(client)).hasSize(4).allSatisfy(
                    version -> assertThat(version.getProjectionFormat()).isEqualTo(1));
            assertThat(answers(client, bus, otherBus)).isEqualTo(before);
        }
    }

    @Test
    void lineGeometryStaysTheSameAfterEachFeedIsRebuilt() throws Exception {
        var shared = GtfsFixtures.lineRoutes();
        byte[] bus = GtfsFixtures.zip(shared);
        shared.replaceAll((file, content) -> content.replace("19.0", "19.1"));
        byte[] otherBus = GtfsFixtures.zip(shared);
        publishWithPreviousImage("mpk", bus, NOW.minus(Duration.ofHours(2)));
        publishWithPreviousImage("mobilis", otherBus, NOW.minus(Duration.ofHours(1)));
        var before = lineDirections();
        assertThat(before).isNotEmpty();

        rebuild("mpk", bus);
        assertThat(lineDirections()).isEqualTo(before);

        rebuild("mobilis", otherBus);
        assertThat(lineDirections()).isEqualTo(before);
    }

    private static List<LineDirection> lineDirections() {
        return LineDirections.from(new PostgresScheduleReader(source, Clock.systemUTC()).lineRouteVariants("198"));
    }

    private void rebuild(String feedSource, byte[] zip) {
        var feed = new FeedId("krakow", feedSource);
        var version = new OutdatedVersion(feed, new ScheduleHash(GtfsFixtures.hash(zip)));
        Path archived = temporary.resolve("archives").resolve(GtfsFixtures.hash(zip) + ".zip");
        assertThat(new PostgresSchedulePublication(source, Clock.systemUTC()).rebuild(version,
                writer -> new StreamingGtfsParser(1024 * 1024).parse(feed, archived, writer)))
                .isEqualTo(PublicationOutcome.REBUILT);
    }

    private static List<MessageLite> answers(LiveClient client, byte[] bus, byte[] otherBus) {
        var stub = client.stub();
        var answers = new ArrayList<MessageLite>();
        for (String feed : SOURCES) answers.add(stub.getCurrentHash(currentRequest(feed)));
        for (String line : List.of("198", "001")) {
            var routes = stub.getLineRoutes(GetLineRoutesRequest.newBuilder().setLineNumber(line).build());
            assertThat(routes.getDirectionsList()).isNotEmpty();
            answers.add(routes);
        }
        for (String trip : List.of("T1", "T2", "T3")) {
            answers.add(trip(stub, bus, "krakow:mpk:" + trip));
            answers.add(trip(stub, otherBus, "krakow:mobilis:" + trip));
        }
        for (String shape : List.of("S1", "S2", "S3")) {
            answers.add(shape(stub, bus, "krakow:mpk:" + shape));
            answers.add(shape(stub, otherBus, "krakow:mobilis:" + shape));
        }
        answers.add(trip(stub, FIRST, "krakow:mpk:001"));
        answers.add(shape(stub, FIRST, "krakow:mpk:0007"));
        answers.add(trip(stub, THIRD, "krakow:tram:001"));
        answers.add(shape(stub, THIRD, "krakow:tram:0007"));
        return answers;
    }

    private static MessageLite trip(ScheduleServiceBlockingStub stub, byte[] zip, String id) {
        return stub.getTripContext(GetTripContextRequest.newBuilder()
                .setHash(GtfsFixtures.hash(zip)).setTripId(id).build());
    }

    private static MessageLite shape(ScheduleServiceBlockingStub stub, byte[] zip, String id) {
        return stub.getShape(GetShapeRequest.newBuilder().setHash(GtfsFixtures.hash(zip)).setShapeId(id).build());
    }

    private static GetCurrentHashRequest currentRequest(String feed) {
        return GetCurrentHashRequest.newBuilder().setFeedId(pl.krktransit.schedule.contracts.v1.FeedId.newBuilder()
                .setCityId("krakow").setSourceId(feed)).build();
    }

    private static List<ScheduleVersion> versions(LiveClient client) {
        return client.stub().listScheduleVersions(ListScheduleVersionsRequest.getDefaultInstance()).getVersionsList();
    }

    private void publishWithPreviousImage(String feedSource, byte[] zip, Instant now) throws IOException, SQLException {
        Path archives = Files.createDirectories(temporary.resolve("archives"));
        Path archived = Files.write(archives.resolve(GtfsFixtures.hash(zip) + ".zip"), zip);
        var feed = new FeedId("krakow", feedSource);
        var rows = PreviousImageSchedule.Rows.from(
                writer -> new StreamingGtfsParser(1024 * 1024).parse(feed, archived, writer));
        previousImage.publish(feed, new ScheduleHash(GtfsFixtures.hash(zip)), rows, now);
    }

    private ConfigurableApplicationContext application(FixtureProvider provider) {
        return new LiveScheduleApplication(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(),
                temporary).start(provider, false);
    }

    private static CycleResult runCycle(ConfigurableApplicationContext application) {
        return application.getBean(ImportCycleRunner.class).runCycle();
    }

    private static long countDays() throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(DAYS_COUNT_SQL);
             var result = statement.executeQuery()) {
            result.next();
            return result.getLong(1);
        }
    }
}
