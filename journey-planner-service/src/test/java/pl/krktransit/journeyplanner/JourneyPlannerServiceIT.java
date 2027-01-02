package pl.krktransit.journeyplanner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static pl.krktransit.journeyplanner.support.RunningPlanner.SCHEDULE_TOKEN;
import static pl.krktransit.journeyplanner.support.RunningPlanner.TOKEN;
import static pl.krktransit.journeyplanner.support.RunningPlanner.at;
import static pl.krktransit.journeyplanner.support.RunningPlanner.request;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.BUS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.DAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.health.v1.HealthCheckResponse.ServingStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import pl.krktransit.journeyplanner.application.port.JourneyRouter;
import pl.krktransit.journeyplanner.application.port.RoutingUsage;
import pl.krktransit.journeyplanner.application.port.RoutingView;
import pl.krktransit.journeyplanner.contracts.v1.Endpoint;
import pl.krktransit.journeyplanner.contracts.v1.JourneyPlannerServiceGrpc;
import pl.krktransit.journeyplanner.contracts.v1.NoticeType;
import pl.krktransit.journeyplanner.contracts.v1.Point;
import pl.krktransit.journeyplanner.contracts.v1.RideLeg;
import pl.krktransit.journeyplanner.contracts.v1.SearchJourneysResponse;
import pl.krktransit.journeyplanner.contracts.v1.SearchStatus;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.timetable.GeoPoint;
import pl.krktransit.journeyplanner.domain.timetable.Stop;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.FakeScheduleService.Method;
import pl.krktransit.journeyplanner.support.RunningPlanner;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

@Timeout(120)
@ExtendWith(OutputCaptureExtension.class)
class JourneyPlannerServiceIT {
    private static final String PLANNER = JourneyPlannerServiceGrpc.SERVICE_NAME;
    private static final VersionId CURRENT = version(BUS, "current");
    private static final String STOP = "9876-54";
    private static final double LATITUDE = 50.0918273;
    private static final double LONGITUDE = 19.9182736;

    @Test
    void healthNeedsTheTokenAndFollowsTheUsableTimetable() {
        try (var planner = new RunningPlanner()) {
            planner.schedule.fail(call -> true, Status.UNAVAILABLE, null);
            planner.start();
            assertRefused(() -> planner.health("", PLANNER), Status.Code.UNAUTHENTICATED);
            assertRefused(() -> planner.health(SCHEDULE_TOKEN, ""), Status.Code.UNAUTHENTICATED);
            awaitFailedCycles(planner);
            assertHealth(planner, ServingStatus.NOT_SERVING);

            planner.schedule.recover();
            planner.schedule.publish(CURRENT, timetable());
            awaitHealth(planner, ServingStatus.SERVING, Duration.ofSeconds(10));

            planner.schedule.fail(call -> true, Status.UNAVAILABLE, null);
            awaitFailedCycles(planner);
            assertHealth(planner, ServingStatus.SERVING);

            planner.clock.advance(Duration.ofDays(1));
            awaitHealth(planner, ServingStatus.NOT_SERVING, Duration.ofSeconds(40));
        }
    }

    @Test
    void searchThroughTheWholeServiceFindsAJourneyWithATransfer() {
        try (var planner = started()) {
            SearchJourneysResponse response = planner.client(TOKEN).searchJourneys(request("A", "C", at("12:00")));

            assertThat(response.getStatus()).isEqualTo(SearchStatus.SEARCH_STATUS_OK);
            assertThat(response.getCards(0).getJourney().getRidesList()).extracting(RideLeg::getLineNumber)
                    .containsExactly("111", "222");
            assertThat(response.getNoticesList()).allSatisfy(notice -> assertThat(notice.getType())
                    .isEqualTo(NoticeType.NOTICE_TYPE_CARRIER_TIMETABLE_UNAVAILABLE)).hasSize(2);
            assertThat(planner.schedule.maximumConcurrency()).isEqualTo(1);
        }
    }

    @Test
    void theTwoTokensAreNotInterchangeable() {
        try (var planner = new RunningPlanner()) {
            planner.schedule.publish(CURRENT, timetable());
            planner.start("--JOURNEY_PLANNER_GRPC_TOKEN=" + TOKEN, "--JOURNEY_PLANNER_SCHEDULE_TOKEN=" + TOKEN);

            assertRefused(() -> planner.client(SCHEDULE_TOKEN).searchJourneys(request("A", "C", at("12:00"))),
                    Status.Code.UNAUTHENTICATED);
            assertRefused(() -> planner.client("").searchJourneys(request("A", "C", at("12:00"))),
                    Status.Code.UNAUTHENTICATED);
            assertThat(planner.client(TOKEN).searchJourneys(request("A", "C", at("12:00"))).getStatus())
                    .isEqualTo(SearchStatus.SEARCH_STATUS_TIMETABLE_UNAVAILABLE);
            assertThat(planner.schedule.requests()).isEmpty();
        }
    }

    @Test
    void loopbackServiceStartsWithoutAnyToken() {
        try (var planner = new RunningPlanner()) {
            planner.schedule.requireToken(null);
            planner.schedule.publish(CURRENT, timetable());
            planner.start(new String[0]);

            await().atMost(Duration.ofSeconds(10)).until(() -> planner.health("", PLANNER) == ServingStatus.SERVING);
        }
    }

    @Test
    void messageAboveSixteenKibibytesIsRefused(CapturedOutput output) {
        try (var planner = started()) {
            var allowed = request("x".repeat(16 * 1024 - 100), "C", at("12:00"));
            var tooLarge = request("x".repeat(16 * 1024), "C", at("12:00"));

            assertRefused(() -> planner.client(TOKEN).searchJourneys(allowed), Status.Code.INVALID_ARGUMENT);
            assertRefused(() -> planner.client(TOKEN).searchJourneys(tooLarge), Status.Code.RESOURCE_EXHAUSTED);
        }
        assertThat(output.getAll()).contains("exception=io.grpc.StatusRuntimeException at=")
                .doesNotContain("xxxx", "exceeds maximum size", TOKEN, SCHEDULE_TOKEN);
    }

    @Test
    void failedSearchLeavesNoRequestDataInTheLog(CapturedOutput output) {
        Instant time = at("12:01").plusSeconds(23);
        Consumer<Set<StopKey>> failure = stops -> {
            throw new IllegalStateException("no route from " + stops + " near " + LATITUDE + "," + LONGITUDE + " at "
                    + time + " or " + time.getEpochSecond());
        };
        try (var planner = started(routerWith(failure))) {
            assertRefused(() -> planner.client(TOKEN).searchJourneys(request(STOP, "C", time)), Status.Code.INTERNAL);
            var near = request(STOP, "C", time).toBuilder().setDestination(Endpoint.newBuilder()
                    .setPoint(Point.newBuilder().setLatitude(LATITUDE).setLongitude(LONGITUDE))).build();
            assertThat(planner.client(TOKEN).searchJourneys(near).getStatus())
                    .isEqualTo(SearchStatus.SEARCH_STATUS_NO_WALKING_ACCESS);
        }
        assertThat(output.getAll())
                .contains("Search failed: exception=java.lang.IllegalStateException at=pl.krktransit.")
                .doesNotContain(STOP, Double.toString(LATITUDE), Double.toString(LONGITUDE), time.toString(),
                        Long.toString(time.getEpochSecond()), "no route from", TOKEN, SCHEDULE_TOKEN);
    }

    @Test
    void closingFinishesTheRunningSearchThenThePoolAndOnlyThenTheScheduleChannel() throws Exception {
        var searching = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var warm = new AtomicBoolean();
        var planner = started(routerWith(stops -> {
            if (warm.get()) {
                searching.countDown();
                awaitRelease(release);
            }
        }));
        try (planner) {
            warm.set(true);
            var running = planner.futureClient().searchJourneys(request("A", "C", at("12:00")));
            assertThat(searching.await(10, TimeUnit.SECONDS)).isTrue();
            var refreshing = planner.schedule.hold(call -> call.method() == Method.LIST);
            assertThat(refreshing.awaitArrival()).isTrue();

            var closing = CompletableFuture.runAsync(planner.context()::close);

            await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertRefused(
                    () -> planner.client(TOKEN).searchJourneys(request("A", "C", at("12:00"))),
                    Status.Code.UNAVAILABLE));
            assertThat(planner.endings).isEmpty();
            release.countDown();
            assertThat(running.get(5, TimeUnit.SECONDS).getStatus()).isEqualTo(SearchStatus.SEARCH_STATUS_OK);
            closing.get(9, TimeUnit.SECONDS);
        }
        assertThat(planner.endings).startsWith(RunningPlanner.GRPC_STOPPED)
                .containsSubsequence("searchPool", "scheduleChannel")
                .containsSubsequence("timetableRefreshJobs", "scheduleChannel");
    }

    private static RunningPlanner started() {
        return started(UnaryOperator.identity());
    }

    private static RunningPlanner started(UnaryOperator<JourneyRouter> around) {
        var planner = new RunningPlanner(around);
        planner.schedule.publish(CURRENT, timetable());
        planner.start();
        awaitHealth(planner, ServingStatus.SERVING, Duration.ofSeconds(10));
        return planner;
    }

    private static Timetable timetable() {
        return new SyntheticTimetable().in(CURRENT)
                .stop(new Stop(CURRENT, STOP, Optional.of(STOP), "Stop", Optional.empty(),
                        Optional.of(new GeoPoint(LATITUDE, LONGITUDE))))
                .trip("first", "111", call("A", "12:05"), call(STOP, "12:10"), call("B", "12:15"))
                .trip("second", "222", call("B", "12:20"), call("C", "12:30")).build();
    }

    private static UnaryOperator<JourneyRouter> routerWith(Consumer<Set<StopKey>> beforeSearch) {
        return router -> (timetable, minimum) -> {
            RoutingView view = router.build(timetable, minimum);
            return new RoutingView() {
                @Override
                public List<Journey> search(SearchMode mode, Set<StopKey> origins, Set<StopKey> destinations,
                                            Instant moment, Duration slice, int transfers, Duration longest) {
                    beforeSearch.accept(origins);
                    return view.search(mode, origins, destinations, moment, slice, transfers, longest);
                }

                @Override
                public RoutingUsage usage() {
                    return view.usage();
                }
            };
        };
    }

    private static void awaitRelease(CountDownLatch release) {
        try {
            assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }

    private static void awaitFailedCycles(RunningPlanner planner) {
        long before = planner.schedule.count(Method.LIST);
        await().atMost(Duration.ofSeconds(10)).until(() -> planner.schedule.count(Method.LIST) >= before + 3);
    }

    private static void awaitHealth(RunningPlanner planner, ServingStatus expected, Duration patience) {
        await().atMost(patience).untilAsserted(() -> assertHealth(planner, expected));
    }

    private static void assertHealth(RunningPlanner planner, ServingStatus expected) {
        assertThat(planner.health(TOKEN, PLANNER)).isEqualTo(expected);
        assertThat(planner.health(TOKEN, "")).isEqualTo(ServingStatus.SERVING);
    }

    private static void assertRefused(Runnable call, Status.Code code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(StatusRuntimeException.class,
                failure -> assertThat(failure.getStatus().getCode()).isEqualTo(code));
    }
}
