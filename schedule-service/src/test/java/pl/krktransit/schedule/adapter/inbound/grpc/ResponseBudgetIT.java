package pl.krktransit.schedule.adapter.inbound.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static pl.krktransit.schedule.domain.schedule.BoardingType.COORDINATE_WITH_DRIVER;
import static pl.krktransit.schedule.domain.schedule.BoardingType.REGULAR;
import static pl.krktransit.schedule.domain.schedule.BoardingType.UNAVAILABLE;

import com.google.protobuf.MessageLite;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.NettyServerBuilder;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import pl.krktransit.schedule.adapter.outbound.postgres.PostgresSchedulePublication;
import pl.krktransit.schedule.adapter.outbound.postgres.PostgresScheduleReader;
import pl.krktransit.schedule.application.querying.ScheduleQueries;
import pl.krktransit.schedule.bootstrap.MigrationCommand;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsRequest;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogRequest;
import pl.krktransit.schedule.contracts.v1.ListScheduleVersionsRequest;
import pl.krktransit.schedule.contracts.v1.ScheduleServiceGrpc;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.schedule.Route;
import pl.krktransit.schedule.domain.schedule.ScheduleCalendar;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;
import pl.krktransit.schedule.domain.schedule.ServiceDateException;
import pl.krktransit.schedule.domain.schedule.Stop;
import pl.krktransit.schedule.domain.schedule.StopTime;
import pl.krktransit.schedule.domain.schedule.Trip;
import pl.krktransit.schedule.support.SchedulePostgresContainer;

@Testcontainers
@Timeout(120)
class ResponseBudgetIT {
    private static final String ADD_PAST_VERSIONS_SQL = "WITH added AS (INSERT INTO gtfs_schedule.schedule_versions "
            + "(feed_key, zip_hash, published_at, superseded_at, planner_format) "
            + "SELECT feed_key, lpad(to_hex(number), 64, '0'), TIMESTAMPTZ '2026-10-17 11:00Z', "
            + "TIMESTAMPTZ '2026-10-17 11:30Z', 1 FROM gtfs_schedule.feeds, generate_series(1, 290) AS number "
            + "WHERE source_id = ? RETURNING version_key) "
            + "INSERT INTO gtfs_schedule.schedule_days (version_key, service_date, trips_count) "
            + "SELECT version_key, DATE '2026-01-01' + day, (ARRAY[0, 1, 127, 128, 2000000000])[day % 5 + 1] "
            + "FROM added, generate_series(0, 799) AS day";
    private static final String ADD_FILLER_FEED_SQL = "WITH feed AS (INSERT INTO gtfs_schedule.feeds "
            + "(city_id, source_id) VALUES ('testcity', ?) RETURNING feed_key) "
            + "INSERT INTO gtfs_schedule.schedule_versions (feed_key, zip_hash, published_at) "
            + "SELECT feed_key, repeat('f', 64), TIMESTAMPTZ '2026-10-17 11:00Z' FROM feed";
    private static final String RENAME_FILLER_FEED_SQL =
            "UPDATE gtfs_schedule.feeds SET source_id = ? WHERE source_id = ?";

    @Container
    private static final SchedulePostgresContainer POSTGRES = new SchedulePostgresContainer();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-17T12:00:00Z"), ZoneOffset.UTC);
    private static final ScheduleHash HASH = new ScheduleHash("a".repeat(64));
    private static final LocalDate MONDAY = LocalDate.of(2026, 10, 5);
    private static final int FOUR_MEBIBYTES = 4_194_304;
    private static final int FIRST_FILLER = 40_000;
    private static final int FIRST_PATTERN_FILLER = 2_200_000;
    private static final int FIRST_LONG_TRIP_FILLER = 1_500_000;
    private static DataSource source;
    private static Server server;
    private static ManagedChannel channel;

    @BeforeAll
    static void startServerOnAnOwnedDatabase() throws IOException {
        source = POSTGRES.dataSource();
        MigrationCommand.migrate(source);
        var loopback = InetAddress.getLoopbackAddress();
        var queries = new ScheduleQueries(new PostgresScheduleReader(source, CLOCK));
        server = NettyServerBuilder.forAddress(new InetSocketAddress(loopback, 0))
                .addService(new ScheduleGrpcEndpoint(queries)).build().start();
        channel = ManagedChannelBuilder.forAddress(loopback.getHostAddress(), server.getPort()).usePlaintext().build();
    }

    @AfterAll
    static void stopServer() throws InterruptedException {
        channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    @Test
    void lowerBoundNeverExceedsTheExactSize() throws SQLException {
        FeedId feed = uniqueFeed();

        publishCatalog(feed, FIRST_FILLER);
        int catalogFiller = fillerGivingExactlyFourMebibytes(FIRST_FILLER, () -> client().getScheduleCatalog(catalogRequest(feed)));
        FeedId fullCatalog = uniqueFeed();
        publishCatalog(fullCatalog, catalogFiller);
        assertExactlyFourMebibytes(client().getScheduleCatalog(catalogRequest(fullCatalog)));

        FeedId patterns = uniqueFeed();
        publishPatterns(patterns, FIRST_PATTERN_FILLER);
        assertThat(client().getLinePatterns(patternsRequest(patterns)).getPatternsCount()).isGreaterThan(100);
        int patternFiller = fillerGivingExactlyFourMebibytes(FIRST_PATTERN_FILLER,
                () -> client().getLinePatterns(patternsRequest(patterns)));
        FeedId fullPatterns = uniqueFeed();
        publishPatterns(fullPatterns, patternFiller);
        assertExactlyFourMebibytes(client().getLinePatterns(patternsRequest(fullPatterns)));
        FeedId single = uniqueFeed();
        publish(single, List.of(new Stop("s", "Ł", null, null, null, null)),
                List.of(new Trip("only", "line", "weekday", null, "x".repeat(FIRST_FILLER), null)),
                List.of(new StopTime("only", 0, "s", 0, 0, REGULAR, REGULAR)));
        assertThat(client().getLinePatterns(patternsRequest(single)).getPatternsCount()).isEqualTo(1);

        assertThat(execute(ADD_PAST_VERSIONS_SQL, feed.sourceId())).isEqualTo(290 * 800);
        String filler = "f".repeat(FIRST_FILLER);
        assertThat(execute(ADD_FILLER_FEED_SQL, filler)).isEqualTo(1);
        int length = fillerGivingExactlyFourMebibytes(FIRST_FILLER, () -> client().listScheduleVersions(versionsRequest()));
        assertThat(execute(RENAME_FILLER_FEED_SQL, "f".repeat(length), filler)).isEqualTo(1);
        assertExactlyFourMebibytes(client().listScheduleVersions(versionsRequest()));
    }

    @Test
    void storedDataOfExactlyFourMebibytesStillPasses() {
        FeedId probe = uniqueFeed();
        publishStop(probe, FIRST_FILLER);
        int filler = fillerGivingExactlyFourMebibytes(FIRST_FILLER, () -> client().getScheduleCatalog(catalogRequest(probe)));
        FeedId exact = uniqueFeed();
        FeedId over = uniqueFeed();
        publishStop(exact, filler);
        publishStop(over, filler + 1);

        assertExactlyFourMebibytes(client().getScheduleCatalog(catalogRequest(exact)));
        var failure = assertThrows(StatusRuntimeException.class,
                () -> client().getScheduleCatalog(catalogRequest(over)));
        assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.RESOURCE_EXHAUSTED);
        assertThat(failure.getTrailers().get(Metadata.Key.of("schedule-error-code", Metadata.ASCII_STRING_MARSHALLER)))
                .isEqualTo("RESPONSE_TOO_LARGE");
    }

    @Test
    void patternsAroundALongTripCountOnlyOnce() {
        FeedId probe = uniqueFeed();
        publishTripsAroundALongOne(probe, FIRST_LONG_TRIP_FILLER);
        assertThat(client().getLinePatterns(patternsRequest(probe)).getPatternsList())
                .extracting(pattern -> pattern.getStopsCount() + " stops, " + pattern.getTripsCount() + " trips")
                .containsExactly("2 stops, 1 trips", "20 stops, 2 trips", "5 stops, 1 trips", "21 stops, 1 trips");
        int filler = fillerGivingExactlyFourMebibytes(FIRST_LONG_TRIP_FILLER,
                () -> client().getLinePatterns(patternsRequest(probe)));
        FeedId exact = uniqueFeed();
        publishTripsAroundALongOne(exact, filler);

        assertExactlyFourMebibytes(client().getLinePatterns(patternsRequest(exact)));
    }

    private static int fillerGivingExactlyFourMebibytes(int firstFiller, Supplier<MessageLite> response) {
        return firstFiller + FOUR_MEBIBYTES - response.get().getSerializedSize();
    }

    private static void assertExactlyFourMebibytes(MessageLite response) {
        assertThat(response.getSerializedSize()).isEqualTo(FOUR_MEBIBYTES);
    }

    private static void publishStop(FeedId feed, int filler) {
        publish(feed, List.of(new Stop("s", "Żabiniec 🚌", null, "x".repeat(filler), 0.0, null),
                new Stop("t", "y".repeat(3_000_000), "", null, null, null)), List.of(), List.of());
    }

    private static void publishCatalog(FeedId feed, int filler) {
        var stops = new ArrayList<Stop>();
        stops.add(new Stop("filler", "x".repeat(filler), null, null, null, null));
        for (int number = 0; number < 10_000; number++) {
            stops.add(new Stop("zażółć" + number, "Łąka 🚌 " + "ż".repeat(number % 200), number % 2 == 0 ? "01" : null,
                    number % 3 == 0 ? "gęślą jaźń ".repeat(20) : null, number % 5 == 0 ? 0.0 : null, 19.9));
        }
        publish(feed, stops, List.of(), List.of());
    }

    private static void publishPatterns(FeedId feed, int filler) {
        var stops = List.of(new Stop("ż🚌", "A", null, null, null, null), new Stop("b", "B", null, null, null, null));
        var trips = new ArrayList<Trip>();
        var calls = new ArrayList<StopTime>();
        trips.add(new Trip("filler", "line", "weekday", null, "x".repeat(filler), null));
        calls.add(new StopTime("filler", 0, "b", 0, 0, REGULAR, REGULAR));
        for (int number = 0; number < 3_000; number++) {
            String id = "kurs-ążź-🚌-" + number;
            String headsign = number % 100 == 0 ? null : "Dworzec Główny " + number % 300;
            trips.add(new Trip(id, "line", "weekday", null, headsign, number % 2 == 0 ? "kształt" : null));
            calls.add(new StopTime(id, 0, "ż🚌", 0, 0, REGULAR, UNAVAILABLE));
            calls.add(new StopTime(id, 200, "b", 90_000 + number, 90_030 + number % 2, COORDINATE_WITH_DRIVER,
                    REGULAR));
            calls.add(new StopTime(id, 2_000_000, "ż🚌", 172_800, 172_800, UNAVAILABLE, REGULAR));
        }
        addTripsWithLongPackedArrivals(trips, calls);
        publish(feed, stops, trips, calls);
    }

    private static void addTripsWithLongPackedArrivals(List<Trip> trips, List<StopTime> calls) {
        for (int number = 0; number < 300; number++) {
            String id = "long" + number;
            trips.add(new Trip(id, "line", "święta", null, "Pętla", null));
            for (int sequence = 0; sequence < 600; sequence++) {
                int seconds = 100_000 + sequence;
                calls.add(new StopTime(id, sequence, "b", seconds, seconds, REGULAR, REGULAR));
            }
        }
    }

    private static void publishTripsAroundALongOne(FeedId feed, int filler) {
        String stop = "s".repeat(50_000);
        var trips = new ArrayList<Trip>();
        var calls = new ArrayList<StopTime>();
        addTrip(trips, calls, "a short", "x".repeat(filler), stop, 2);
        addTrip(trips, calls, "b long", "Pętla", stop, 20);
        addTrip(trips, calls, "c repeated", "Pętla", stop, 20);
        addTrip(trips, calls, "d shorter", null, stop, 5);
        addTrip(trips, calls, "e longest", null, stop, 21);
        publish(feed, List.of(new Stop(stop, "A", null, null, null, null)), trips, calls);
    }

    private static void addTrip(List<Trip> trips, List<StopTime> calls, String id, String headsign, String stop,
                                int stopsCount) {
        trips.add(new Trip(id, "line", "weekday", null, headsign, null));
        for (int sequence = 0; sequence < stopsCount; sequence++) {
            calls.add(new StopTime(id, sequence, stop, 0, 0, REGULAR, REGULAR));
        }
    }

    private static void publish(FeedId feed, List<Stop> stops, List<Trip> trips, List<StopTime> calls) {
        var calendar = ScheduleCalendar.of(List.of(),
                List.of(new ServiceDateException("weekday", MONDAY, ServiceDateException.Type.ADDED),
                        new ServiceDateException("święta", MONDAY.plusDays(2), ServiceDateException.Type.ADDED)));
        new PostgresSchedulePublication(source, CLOCK).publish(feed, HASH, writer -> {
            writer.writeRoutes(List.of(new Route("line", "100", 0), new Route("other", "ż", null))::forEach);
            writer.writeStops(stops::forEach);
            writer.writeTrips(trips::forEach);
            writer.writeStopTimes(calls::forEach);
            writer.writeShapePoints(receiver -> {});
            writer.writeCalendar(calendar);
        });
    }

    private static ScheduleServiceGrpc.ScheduleServiceBlockingStub client() {
        return ScheduleServiceGrpc.newBlockingStub(channel).withDeadlineAfter(60, TimeUnit.SECONDS);
    }

    private static ListScheduleVersionsRequest versionsRequest() {
        return ListScheduleVersionsRequest.getDefaultInstance();
    }

    private static GetScheduleCatalogRequest catalogRequest(FeedId feed) {
        return GetScheduleCatalogRequest.newBuilder().setFeedId(contractFeed(feed)).setHash(HASH.value()).build();
    }

    private static GetLinePatternsRequest patternsRequest(FeedId feed) {
        return GetLinePatternsRequest.newBuilder().setFeedId(contractFeed(feed)).setHash(HASH.value())
                .setRouteId("line").build();
    }

    private static pl.krktransit.schedule.contracts.v1.FeedId contractFeed(FeedId feed) {
        return pl.krktransit.schedule.contracts.v1.FeedId.newBuilder()
                .setCityId(feed.cityId()).setSourceId(feed.sourceId()).build();
    }

    private static int execute(String sql, String... parameters) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < parameters.length; index++) statement.setString(index + 1, parameters[index]);
            return statement.executeUpdate();
        }
    }

    private static FeedId uniqueFeed() {
        return new FeedId("testcity", "pg" + UUID.randomUUID().toString().replace("-", ""));
    }
}
