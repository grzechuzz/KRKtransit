package pl.krktransit.journeyplanner.application.timetable;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.BUS;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.MOBILIS;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.TODAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import io.grpc.Status;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.adapter.outbound.raptor.RaptorJourneyRouter;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;
import pl.krktransit.schedule.contracts.v1.CalendarIssue;

class ReadinessTest {
    private static final VersionId CURRENT = version(BUS, "current");
    private static final VersionId NEXT = version(BUS, "next");

    private final RefreshedTimetable planner = new RefreshedTimetable(new RaptorJourneyRouter());
    private final Readiness readiness = new Readiness(planner.current, planner.clock);

    @AfterEach
    void stop() {
        planner.close();
    }

    @Test
    void oneCarrierWithTodayLoadedIsEnoughEvenWithoutAnyTrip() {
        assertThat(readiness.assess().serving()).isFalse();

        planner.publish(CURRENT, 1, 1, "111");
        planner.schedule.calendar(CURRENT, TODAY);
        planner.refresh.runCycle();

        assertThat(readiness.assess().serving()).isTrue();
        assertThat(readiness.assess().ready(BUS)).isTrue();
        assertThat(readiness.assess().ready(MOBILIS)).isFalse();
    }

    @Test
    void failedRefreshesKeepReadinessUntilTheLastLoadedDayPassesAndALaterSuccessRestoresIt() {
        planner.publish(CURRENT, 0, 0, "111");
        planner.refresh.runCycle();
        planner.schedule.fail(request -> true, Status.UNAVAILABLE, null);
        planner.refresh.runCycle();
        planner.refresh.runCycle();
        assertThat(readiness.assess().serving()).isTrue();

        planner.nextDay();
        planner.refresh.runCycle();
        assertThat(readiness.assess().serving()).isFalse();

        planner.schedule.recover();
        planner.publish(NEXT, 1, 13, "111");
        planner.refresh.runCycle();
        assertThat(readiness.assess().serving()).isTrue();
    }

    @Test
    void carriersThatAllLoseTheirCalendarLeaveThePlannerNotReady() {
        VersionId mobilis = version(SyntheticTimetable.MOBILIS, "current");
        planner.publish(CURRENT, -1, 13, "111");
        planner.publish(mobilis, -1, 13, "201");
        planner.refresh.runCycle();
        assertThat(readiness.assess().serving()).isTrue();

        planner.schedule.noCalendar(CURRENT, CalendarIssue.CALENDAR_ISSUE_RANGE_TOO_LONG);
        planner.schedule.noCalendar(mobilis, CalendarIssue.CALENDAR_ISSUE_RANGE_TOO_LONG);
        planner.refresh.runCycle();

        assertThat(planner.snapshot().carriers()).isEmpty();
        assertThat(readiness.assess().serving()).isFalse();
    }
}
