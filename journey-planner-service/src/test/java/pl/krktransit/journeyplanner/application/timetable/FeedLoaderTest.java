package pl.krktransit.journeyplanner.application.timetable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.BUS;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.MOBILIS;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.TODAY;
import static pl.krktransit.journeyplanner.support.FakeScheduleService.routeId;
import static pl.krktransit.journeyplanner.support.FakeScheduleService.serviceId;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import io.grpc.Status;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.application.port.SourceFailure;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.Trip;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.FakeScheduleService.Method;
import pl.krktransit.journeyplanner.support.FakeScheduleService.Request;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsResponse;
import pl.krktransit.schedule.contracts.v1.PatternTrip;

class FeedLoaderTest {
    private static final VersionId OLDEST = version(BUS, "oldest");
    private static final VersionId OLDER = version(BUS, "older");
    private static final VersionId CURRENT = version(BUS, "current");
    private static final VersionId NEXT = version(BUS, "next");
    private static final VersionId SUBURBAN = version(MOBILIS, "suburban");

    private final LoadingCycle cycle = new LoadingCycle(TimetableLimits.STANDARD);

    @AfterEach
    void stop() {
        cycle.close();
    }

    @Test
    void currentVersionIsRequestedBeforeTheOlderOneAndOnlyForTheChosenDays() {
        cycle.publish(OLDER, -1, 13, "111", "304");
        cycle.publish(CURRENT, 1, 20, "111");

        cycle.run();

        assertThat(cycle.schedule.requests()).extracting(Request::method, Request::hash).containsExactly(
                tuple(Method.LIST, ""),
                tuple(Method.CATALOG, CURRENT.hash()),
                tuple(Method.PATTERNS, CURRENT.hash()),
                tuple(Method.CATALOG, OLDER.hash()),
                tuple(Method.PATTERNS, OLDER.hash()),
                tuple(Method.PATTERNS, OLDER.hash()));
        assertThat(cycle.lineReads(CURRENT).getFirst().serviceIds()).hasSize(13)
                .contains(service(1), service(13)).doesNotContain(service(14));
        assertThat(cycle.lineReads(OLDER)).allSatisfy(read ->
                assertThat(read.serviceIds()).containsExactly(service(-1), service(0)));
        assertThat(cycle.working(BUS).size()).isEqualTo(new TimetableSize(17, 34));
        assertThat(cycle.working(BUS).stops()).hasSize(4);
    }

    @Test
    void failureHalfwayDropsTheWholeNewSetOfThatFeedAndLeavesTheOthersAlone() {
        cycle.publish(OLDER, -1, 13, "111");
        cycle.run();
        cycle.publish(CURRENT, -1, 13, "111", "304");
        cycle.publish(SUBURBAN, -1, 13, "201");
        cycle.schedule.fail(request -> request.routeId().equals(routeId("304")), Status.UNAVAILABLE, null);

        Map<FeedId, FeedOutcome> outcomes = cycle.run();

        assertThat(cycle.lineReads(CURRENT)).hasSize(2);
        assertThat(cycle.working(BUS).days().versions()).containsExactly(OLDER);
        assertThat(cycle.working(BUS).trips()).hasSize(15).allMatch(trip -> trip.version().equals(OLDER));
        assertThat(outcomes.get(BUS).failure()).containsInstanceOf(SourceFailure.class);
        assertThat(outcomes.get(MOBILIS).failure()).isEmpty();
        assertThat(cycle.working(MOBILIS).trips()).hasSize(15);

        cycle.schedule.recover();
        cycle.run();
        assertThat(cycle.working(BUS).days().versions()).containsExactly(CURRENT);
        assertThat(cycle.working(BUS).trips()).hasSize(30);
        assertThat(cycle.reads(SUBURBAN)).isEmpty();
    }

    @Test
    void loadedOlderVersionIsNotReadAgainWhenAnotherOneTurnsOutUnusable() {
        cycle.publish(OLDEST, -1, -1, "111");
        cycle.publish(OLDER, 0, 0, "111", "304");
        cycle.publish(CURRENT, 1, 13, "111");
        cycle.schedule.fail(request -> request.hash().equals(OLDEST.hash()), Status.RESOURCE_EXHAUSTED,
                "RESPONSE_TOO_LARGE");

        cycle.run();

        assertThat(cycle.reads(OLDER)).extracting(Request::method)
                .containsExactly(Method.CATALOG, Method.PATTERNS, Method.PATTERNS);
        assertThat(cycle.working(BUS).days().versions()).containsExactly(CURRENT, OLDER);
        assertThat(cycle.workingTrips(BUS)).hasSize(15).contains("trip-111-0", "trip-304-0");
    }

    @Test
    void uncodedExhaustionIsRetriedInTheNextCycle() {
        cycle.publish(CURRENT, -1, 13, "111");
        cycle.schedule.fail(request -> request.hash().equals(CURRENT.hash()), Status.RESOURCE_EXHAUSTED, null);
        cycle.run();
        assertThat(cycle.works(BUS)).isFalse();
        cycle.schedule.recover();

        cycle.run();

        assertThat(cycle.working(BUS).days().versions()).containsExactly(CURRENT);
    }

    @Test
    void newDayFetchesOnlyMissingServicesAndReusesEverythingElseEvenFromAVanishedVersion() {
        cycle.publish(OLDER, -1, 13, "111");
        cycle.publish(CURRENT, 1, 20, "111", "304");
        cycle.schedule.rewritePatterns(FeedLoaderTest::withOneBrokenTrip);
        cycle.run();
        Trip tomorrow = trip("trip-111-1");
        assertThat(cycle.working(BUS).skippedTrips()).isEqualTo(3);
        cycle.schedule.remove(OLDER);

        Map<FeedId, FeedOutcome> outcomes = cycle.runOn(TODAY.plusDays(1));

        assertThat(cycle.reads(OLDER)).isEmpty();
        assertThat(cycle.reads(CURRENT)).extracting(Request::method).containsOnly(Method.PATTERNS);
        assertThat(cycle.lineReads(CURRENT)).hasSize(2).allSatisfy(read ->
                assertThat(read.serviceIds()).containsExactly(service(14)));
        assertThat(cycle.workingTrips(BUS)).hasSize(29).contains("trip-111-0", "trip-111-14", "trip-304-14")
                .doesNotContain("trip-111--1");
        assertThat(trip("trip-111-1").visits()).isSameAs(tomorrow.visits());
        assertThat(trip("trip-111-1").times()).isSameAs(tomorrow.times());
        assertThat(cycle.working(BUS).skippedTrips()).isEqualTo(5);
        assertThat(outcomes.get(BUS).failure()).isEmpty();
    }

    @Test
    void versionWithATooLargeReplyIsNotReadAgainUntilTheHashChanges() {
        cycle.publish(OLDER, -1, 13, "111");
        cycle.run();
        cycle.publish(CURRENT, -1, 13, "111", "304");
        cycle.schedule.fail(request -> request.hash().equals(CURRENT.hash()) && request.method() == Method.PATTERNS,
                Status.RESOURCE_EXHAUSTED, "RESPONSE_TOO_LARGE");

        cycle.run();
        assertThat(cycle.lineReads(CURRENT)).hasSize(1);
        cycle.schedule.recover();
        cycle.publish(SUBURBAN, -1, 13, "201");
        cycle.run();
        cycle.run();

        assertThat(cycle.reads(CURRENT)).isEmpty();
        assertThat(cycle.working(BUS).days().versions()).containsExactly(OLDER);
        cycle.publish(NEXT, -1, 13, "111");
        cycle.run();
        assertThat(cycle.working(BUS).days().versions()).containsExactly(NEXT);
    }

    @Test
    void currentVersionWithoutACalendarRemovesTheCarrierInsteadOfKeepingItsPreviousSet() {
        cycle.publish(OLDER, -1, 13, "111");
        cycle.run();
        cycle.publish(CURRENT, -1, 13, "111");
        cycle.publish(SUBURBAN, -1, 13, "201");
        cycle.schedule.fail(request -> request.hash().equals(CURRENT.hash()), Status.FAILED_PRECONDITION,
                "CALENDAR_UNAVAILABLE");

        cycle.run();

        assertThat(cycle.works(BUS)).isFalse();
        assertThat(cycle.works(MOBILIS)).isTrue();
        cycle.schedule.recover();
        cycle.run();
        assertThat(cycle.working(BUS).days().versions()).containsExactly(CURRENT);
    }

    private Trip trip(String tripId) {
        return cycle.working(BUS).trips().stream().filter(trip -> trip.id().value().equals(tripId)).findFirst()
                .orElseThrow();
    }

    private static String service(int offset) {
        return serviceId(Set.of(TODAY.plusDays(offset)));
    }

    private static GetLinePatternsResponse withOneBrokenTrip(GetLinePatternsResponse response) {
        PatternTrip broken = response.getPatterns(0).getTrips(0).toBuilder().clearArrivalSeconds().build();
        return response.toBuilder()
                .setPatterns(0, response.getPatterns(0).toBuilder().addTrips(broken)).build();
    }
}
