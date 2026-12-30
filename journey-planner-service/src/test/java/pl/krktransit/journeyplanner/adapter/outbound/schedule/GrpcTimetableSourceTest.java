package pl.krktransit.journeyplanner.adapter.outbound.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.BUS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.DAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.MOBILIS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.TRAM;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.netty.NettyChannelBuilder;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import pl.krktransit.journeyplanner.application.port.LineTrips;
import pl.krktransit.journeyplanner.application.port.ListedVersion;
import pl.krktransit.journeyplanner.application.port.SourceFailure;
import pl.krktransit.journeyplanner.application.port.VersionCatalog;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.FakeScheduleService;
import pl.krktransit.journeyplanner.support.FakeScheduleService.Method;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;
import pl.krktransit.schedule.contracts.v1.CalendarIssue;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsResponse;

class GrpcTimetableSourceTest {
    private static final String TOKEN = "schedule-secret";
    private static final VersionId CURRENT = version(BUS, "current");

    private final Timetable timetable = new SyntheticTimetable()
            .trip("trip-1", "111", call("A", "8:00"), call("B", "8:10", "8:11"))
            .in(version(MOBILIS, "current")).trip("trip-2", "201", call("C", "9:00"), call("D", "9:10"))
            .in(version(TRAM, "current")).trip("trip-3", "1", call("E", "9:00"), call("F", "9:10"))
            .build();
    private final FakeScheduleService fake = new FakeScheduleService().publish(CURRENT, timetable);
    private final GrpcTimetableSource source = new GrpcTimetableSource(fake.channel(), TOKEN);

    @AfterEach
    void stop() {
        fake.close();
    }

    @Test
    void everyReadCarriesTheTokenAndADeadlineAndMapsStatesCalendarsAndTrips() {
        fake.publish(version(MOBILIS, "current"), timetable).publish(version(TRAM, "current"), timetable)
                .calendar(CURRENT, DAY.plusDays(1)).notReady(version(MOBILIS, "current"))
                .noCalendar(version(TRAM, "current"), CalendarIssue.CALENDAR_ISSUE_TOO_MANY_SERVICE_DAYS);

        List<ListedVersion> versions = source.versions();

        assertThat(versions).extracting(ListedVersion::state).containsExactly(ListedVersion.State.READY,
                ListedVersion.State.NOT_READY, ListedVersion.State.NO_CALENDAR);
        assertThat(versions.getFirst().days()).containsExactly(Map.entry(DAY, 1), Map.entry(DAY.plusDays(1), 0));
        assertThat(versions.getFirst().version()).isEqualTo(CURRENT);
        assertThat(versions.getFirst().current()).isTrue();
        assertThat(versions.getFirst().publishedAt()).isEqualTo(Instant.parse("2027-01-01T00:00:00Z"));
        assertThat(versions.get(2).days()).isEmpty();

        fake.rewriteListing(listing -> listing.toBuilder()
                .setVersions(0, listing.getVersions(0).toBuilder().setStateValue(99)
                        .setAvailableUntil(listing.getVersions(0).getPublishedAt()))
                .build());
        ListedVersion unknown = source.versions().getFirst();
        assertThat(unknown.state()).isEqualTo(ListedVersion.State.UNKNOWN);
        assertThat(unknown.current()).isFalse();

        VersionCatalog catalog = source.catalog(CURRENT);
        LineTrips trips = source.lineTrips(catalog, catalog.lines().getFirst(), catalog.services());

        assertThat(trips.trips()).containsExactlyElementsOf(List.of(SyntheticTimetable.find(timetable, "trip-1")));
        assertThat(trips.skippedTrips()).isZero();
        assertThat(fake.requests()).allSatisfy(request -> assertThat(request.authorization())
                .isEqualTo("Bearer " + TOKEN));
        assertThat(fake.requests()).allSatisfy(request -> assertThat(request.timeLeft())
                .isBetween(Duration.ofSeconds(3), request.method() == Method.LIST
                        ? Duration.ofSeconds(5) : Duration.ofSeconds(10)));
        assertThat(fake.requests().getLast().timeLeft()).isGreaterThan(Duration.ofSeconds(8));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "UNAVAILABLE, -, TEMPORARY",
            "UNAVAILABLE, STORAGE_UNAVAILABLE, TEMPORARY",
            "DEADLINE_EXCEEDED, -, TEMPORARY",
            "INTERNAL, STORAGE_READ_FAILED, TEMPORARY",
            "RESOURCE_EXHAUSTED, CONCURRENCY_LIMIT_REACHED, TEMPORARY",
            "RESOURCE_EXHAUSTED, RESPONSE_TOO_LARGE, RESPONSE_TOO_LARGE",
            "RESOURCE_EXHAUSTED, -, RESPONSE_TOO_LARGE",
            "FAILED_PRECONDITION, VERSION_UNAVAILABLE, VERSION_GONE",
            "FAILED_PRECONDITION, PROJECTION_NOT_READY, VERSION_GONE",
            "FAILED_PRECONDITION, CALENDAR_UNAVAILABLE, NO_CALENDAR",
            "UNAUTHENTICATED, -, CONFIGURATION",
            "NOT_FOUND, UNKNOWN_FEED, CONFIGURATION",
            "NOT_FOUND, ENTITY_NOT_FOUND, CONFIGURATION",
            "INVALID_ARGUMENT, INVALID_ARGUMENT, CONFIGURATION"})
    void everyRefusalBecomesOneKindOfFailureWithoutForeignText(Status.Code status, String code,
                                                              SourceFailure.Kind kind) {
        VersionCatalog catalog = source.catalog(CURRENT);
        fake.fail(request -> true, Status.fromCode(status).withDescription("stop 123 " + TOKEN), code);

        SourceFailure failure = catchThrowableOfType(SourceFailure.class,
                () -> source.lineTrips(catalog, catalog.lines().getFirst(), catalog.services()));

        assertThat(failure.kind()).isEqualTo(kind);
        assertThat(failure.code()).isEqualTo(code == null ? status.name() : code);
        assertThat(failure).hasMessage("schedule read failed: read=LINE feed=" + BUS.name() + " hash="
                + CURRENT.hash() + " route_id=route-111 code=" + failure.code());
        assertThat(failure.getCause()).isNull();
    }

    @Test
    void repliesAreAcceptedUpToEightMebibytesAndNoFurther() {
        ManagedChannel network = NettyChannelBuilder.forAddress(new InetSocketAddress("127.0.0.1", fake.listen()))
                .usePlaintext().build();
        try {
            GrpcTimetableSource remote = new GrpcTimetableSource(network, TOKEN);
            padStopName(6 * 1024 * 1024);
            assertThat(remote.catalog(CURRENT).stops()).isNotEmpty();

            padStopName(8 * 1024 * 1024);
            assertThatThrownBy(() -> remote.catalog(CURRENT)).isInstanceOfSatisfying(SourceFailure.class,
                    failure -> assertThat(failure.kind()).isEqualTo(SourceFailure.Kind.RESPONSE_TOO_LARGE));
        } finally {
            network.shutdownNow();
        }
    }

    @Test
    void anEmptyServiceListNeverReachesSchedule() {
        VersionCatalog catalog = source.catalog(CURRENT);
        VersionCatalog.Line line = catalog.lines().getFirst();

        LineTrips none = source.lineTrips(catalog, line, Map.of());
        LineTrips dayless = source.lineTrips(catalog, line, Map.of("idle", Set.of()));

        assertThat(none.trips()).isEmpty();
        assertThat(dayless.trips()).isEmpty();
        assertThat(fake.count(Method.PATTERNS)).isZero();
    }

    @Test
    void aReplyForAnotherVersionOrLineIsRejected() {
        VersionCatalog catalog = source.catalog(CURRENT);
        VersionCatalog.Line line = catalog.lines().getFirst();

        fake.rewritePatterns(reply -> reply.toBuilder().setHash("f".repeat(64)).build());
        assertRejected(() -> source.lineTrips(catalog, line, catalog.services()));
        fake.rewritePatterns(reply -> reply.toBuilder().setRouteId("route-999").build());
        assertRejected(() -> source.lineTrips(catalog, line, catalog.services()));
        fake.rewriteCatalog(reply -> reply.toBuilder().setHash("f".repeat(64)).build());
        assertRejected(() -> source.catalog(CURRENT));
    }

    @Test
    void tripSentWithoutDeparturesLeavesEveryStopWhenItArrives() {
        fake.publish(CURRENT, new SyntheticTimetable().trip("trip-1", "111", call("A", "8:00"), call("B", "8:10"))
                .build());
        List<GetLinePatternsResponse> sent = new CopyOnWriteArrayList<>();
        fake.rewritePatterns(reply -> {
            sent.add(reply);
            return reply;
        });
        VersionCatalog catalog = source.catalog(CURRENT);

        LineTrips trips = source.lineTrips(catalog, catalog.lines().getFirst(), catalog.services());

        assertThat(sent).singleElement().satisfies(reply -> assertThat(reply.getPatterns(0).getTrips(0)
                .getDepartureSecondsList()).isEmpty());
        assertThat(trips.skippedTrips()).isZero();
        assertThat(trips.trips()).singleElement().satisfies(trip -> assertThat(
                List.of(trip.times().departure(0), trip.times().departure(1)))
                .containsExactly(SyntheticTimetable.seconds("8:00"), SyntheticTimetable.seconds("8:10")));
    }

    @Test
    void neverRunsTwoCallsAtOnce() throws InterruptedException {
        FakeScheduleService.Hold hold = fake.hold(request -> true);
        Thread first = Thread.ofPlatform().start(source::versions);
        assertThat(hold.awaitArrival()).isTrue();
        Thread second = Thread.ofPlatform().start(() -> source.catalog(CURRENT));

        assertThat(hold.awaitArrival(Duration.ofMillis(300))).isFalse();
        hold.release();
        first.join(Duration.ofSeconds(5));
        second.join(Duration.ofSeconds(5));

        assertThat(fake.requests()).hasSize(2);
        assertThat(fake.maximumConcurrency()).isEqualTo(1);
    }

    private void padStopName(int length) {
        fake.rewriteCatalog(catalog -> catalog.toBuilder()
                .setStops(0, catalog.getStops(0).toBuilder().setStopName("x".repeat(length))).build());
    }

    private static void assertRejected(Runnable read) {
        assertThatThrownBy(read::run).isInstanceOfSatisfying(SourceFailure.class, failure -> {
            assertThat(failure.kind()).isEqualTo(SourceFailure.Kind.CONFIGURATION);
            assertThat(failure.code()).isEqualTo("INVALID_RESPONSE");
        });
    }
}
