package pl.krktransit.journeyplanner.application.timetable;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.BUS;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.MOBILIS;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.TODAY;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.TRAM;
import static pl.krktransit.journeyplanner.support.FakeScheduleService.routeId;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import io.grpc.Status;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.adapter.outbound.raptor.RaptorJourneyRouter;
import pl.krktransit.journeyplanner.application.port.ListedVersion;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.FakeScheduleService.Hold;
import pl.krktransit.journeyplanner.support.FakeScheduleService.Method;
import pl.krktransit.schedule.contracts.v1.CalendarIssue;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsResponse;
import pl.krktransit.schedule.contracts.v1.LinePattern;

class TimetableRefreshTest {
    private static final VersionId OLDER = version(BUS, "older");
    private static final VersionId CURRENT = version(BUS, "current");
    private static final VersionId NEXT = version(BUS, "next");
    private static final VersionId SUBURBAN = version(MOBILIS, "suburban");
    private static final VersionId TRAMS = version(TRAM, "trams");

    private final RefreshedTimetable planner = new RefreshedTimetable(new RaptorJourneyRouter());

    @AfterEach
    void stop() {
        planner.close();
    }

    @Test
    void firstSnapshotNeedsOneWorkingFeedAndTheOthersJoinLater() {
        planner.refresh.runCycle();
        assertThat(planner.current.snapshot()).isEmpty();
        planner.publish(CURRENT, -1, 13, "111");
        planner.publish(SUBURBAN, -1, 13, "201");
        planner.schedule.fail(request -> request.hash().equals(SUBURBAN.hash()), Status.UNAVAILABLE, null);

        TimetableSnapshot first = planner.refreshed();
        planner.schedule.recover();
        TimetableSnapshot second = planner.refreshed();

        assertThat(first.carriers()).containsOnlyKeys(BUS);
        assertThat(first.unavailable()).containsExactly(MOBILIS, TRAM);
        assertThat(first.routing()).isPresent();
        assertThat(first.builtAt()).isEqualTo(planner.clock.instant());
        assertThat(second.carriers()).containsOnlyKeys(BUS, MOBILIS);
        assertThat(second.unavailable()).containsExactly(TRAM);
        assertThat(second.timetable().trips()).hasSize(30);
        assertThat(planner.drainedFailures()).containsExactly(0, 1, 0);
    }

    @Test
    void unchangedListingAndARetainedDayNeverStartABuild() {
        planner.publish(OLDER, -1, 13, "111");
        planner.publish(CURRENT, 1, 13, "111");
        TimetableSnapshot loaded = planner.refreshed();
        planner.schedule.forgetRequests();

        TimetableSnapshot unchanged = planner.refreshed();
        planner.schedule.remove(OLDER);
        planner.refresh.runCycle();
        TimetableSnapshot retained = planner.refreshed();

        assertThat(unchanged).isSameAs(loaded);
        assertThat(retained).isSameAs(loaded);
        assertThat(retained.carriers().get(BUS).days().datesOf(OLDER)).containsExactly(TODAY.minusDays(1), TODAY);
        assertThat(planner.reads()).isEmpty();
    }

    @Test
    void versionExpiringDuringItsDownloadLeavesTheSnapshotAndTheNextCycleSucceeds() throws Exception {
        planner.publish(OLDER, -1, 13, "111");
        TimetableSnapshot working = planner.refreshed();
        planner.publish(CURRENT, -1, 13, "111", "304");
        Hold secondLine = planner.schedule.hold(request -> request.routeId().equals(routeId("304")));

        CompletableFuture<Void> cycle = CompletableFuture.runAsync(planner.refresh::runCycle);
        assertThat(secondLine.awaitArrival()).isTrue();
        planner.publish(NEXT, -1, 13, "578");
        planner.schedule.remove(CURRENT);
        secondLine.release();
        cycle.get(10, TimeUnit.SECONDS);

        assertThat(planner.snapshot()).isSameAs(working);
        assertThat(planner.drainedFailures()).containsExactly(1, 0, 0);
        assertThat(planner.refreshed().carriers().get(BUS).days().versions()).containsExactly(NEXT);
        assertThat(planner.drainedFailures()).containsExactly(0, 0, 0);
    }

    @Test
    void feedFailingAfterMidnightKeepsItsSetWhileTheWindowReachesTheLatestLoadedDay() {
        planner.publish(CURRENT, -1, 14, "111");
        planner.publish(SUBURBAN, -1, 14, "201");
        TimetableSnapshot before = planner.refreshed();
        planner.nextDay();
        planner.schedule.fail(request -> request.hash().equals(CURRENT.hash()), Status.UNAVAILABLE, null);

        TimetableSnapshot after = planner.refreshed();
        TimetableSnapshot repeated = planner.refreshed();

        assertThat(before.lastLoadedDate()).contains(TODAY.plusDays(13));
        assertThat(after.lastLoadedDate()).contains(TODAY.plusDays(14));
        assertThat(after.carriers().get(BUS).days().loadedDates()).first().isEqualTo(TODAY);
        assertThat(after.carriers().get(BUS).days().loadedDates()).last().isEqualTo(TODAY.plusDays(13));
        assertThat(after.carriers().get(BUS).days().days().get(TODAY.plusDays(14)).state())
                .isEqualTo(DayState.NOT_LOADED);
        assertThat(after.timetable().days())
                .containsExactlyElementsOf(new ServiceWindow(TODAY.plusDays(1)).dates());
        assertThat(after.routing().orElseThrow().usage().days()).isEqualTo(15);
        assertThat(repeated).isSameAs(after);
        assertThat(planner.drainedFailures()).containsExactly(2, 0, 0);
    }

    @Test
    void carriersAllWithoutACalendarLeaveASnapshotWithoutRouting() {
        planner.publish(CURRENT, -1, 13, "111");
        planner.publish(TRAMS, -1, 13, "8");
        planner.refresh.runCycle();
        planner.schedule.noCalendar(CURRENT, CalendarIssue.CALENDAR_ISSUE_TOO_MANY_SERVICE_DAYS);
        planner.schedule.noCalendar(TRAMS, CalendarIssue.CALENDAR_ISSUE_TOO_MANY_SERVICE_DAYS);

        TimetableSnapshot empty = planner.refreshed();
        TimetableSnapshot repeated = planner.refreshed();
        planner.publish(NEXT, -1, 13, "111");
        TimetableSnapshot restored = planner.refreshed();

        assertThat(empty.carriers()).isEmpty();
        assertThat(empty.unavailable()).containsExactly(BUS, MOBILIS, TRAM);
        assertThat(empty.routing()).isEmpty();
        assertThat(empty.lastLoadedDate()).isEmpty();
        assertThat(repeated).isSameAs(empty);
        assertThat(restored.carriers()).containsOnlyKeys(BUS);
        assertThat(restored.routing()).isPresent();
    }

    @Test
    void patternWhoseOnlyTripIsBrokenDoesNotBlockTheBuild() {
        planner.publish(CURRENT, 0, 0, "111", "304");
        planner.schedule.rewritePatterns(TimetableRefreshTest::withoutArrivalsOnLine304);

        TimetableSnapshot snapshot = planner.refreshed();

        assertThat(snapshot.timetable().trips()).extracting(trip -> trip.line()).containsExactly("111");
        assertThat(snapshot.carriers().get(BUS).skippedTrips()).isEqualTo(1);
        assertThat(planner.drainedFailures()).containsExactly(0, 0, 0);
    }

    @Test
    void historyRemembersTheLastReadableListingAndCountsAFailedOneForEveryFeed() {
        assertThat(planner.history.listedAt()).isEmpty();
        planner.publish(OLDER, -1, 13, "111");
        planner.publish(CURRENT, -1, 13, "111");
        TimetableSnapshot working = planner.refreshed();
        Instant listedAt = planner.clock.instant();
        planner.clock.advance(Duration.ofSeconds(30));
        planner.schedule.fail(request -> request.method() == Method.LIST, Status.UNAVAILABLE, null);

        assertThat(planner.refreshed()).isSameAs(working);

        assertThat(planner.history.listedAt()).contains(listedAt);
        assertThat(planner.history.currentVersion(BUS)).map(ListedVersion::version).contains(CURRENT);
        assertThat(planner.history.currentVersion(MOBILIS)).isEmpty();
        assertThat(planner.drainedFailures()).containsExactly(1, 1, 1);
        assertThat(planner.drainedFailures()).containsExactly(0, 0, 0);
    }

    private static GetLinePatternsResponse withoutArrivalsOnLine304(GetLinePatternsResponse response) {
        if (!response.getRouteId().equals(routeId("304"))) {
            return response;
        }
        GetLinePatternsResponse.Builder broken = response.toBuilder();
        for (LinePattern.Builder pattern : broken.getPatternsBuilderList()) {
            pattern.getTripsBuilderList().forEach(trip -> trip.clearArrivalSeconds());
        }
        return broken.build();
    }
}
