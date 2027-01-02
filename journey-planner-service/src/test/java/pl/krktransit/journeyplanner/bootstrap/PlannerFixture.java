package pl.krktransit.journeyplanner.bootstrap;

import static pl.krktransit.journeyplanner.support.SyntheticTimetable.seconds;

import java.util.List;
import pl.krktransit.journeyplanner.adapter.outbound.raptor.RaptorJourneyRouter;
import pl.krktransit.journeyplanner.adapter.outbound.schedule.GrpcTimetableSource;
import pl.krktransit.journeyplanner.application.timetable.CurrentTimetable;
import pl.krktransit.journeyplanner.application.timetable.RefreshHistory;
import pl.krktransit.journeyplanner.application.timetable.SnapshotBuilder;
import pl.krktransit.journeyplanner.application.timetable.TimetableLimits;
import pl.krktransit.journeyplanner.application.timetable.TimetableRefresh;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.FakeScheduleService;
import pl.krktransit.journeyplanner.support.MutableClock;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

final class PlannerFixture implements AutoCloseable {
    static final List<FeedId> FEEDS = List.of(SyntheticTimetable.BUS, SyntheticTimetable.MOBILIS,
            SyntheticTimetable.TRAM);

    final FakeScheduleService schedule = new FakeScheduleService();
    final MutableClock clock = new MutableClock(new ServiceDay(SyntheticTimetable.DAY).at(seconds("12:00")));
    final CurrentTimetable current = new CurrentTimetable();
    final RefreshHistory history = new RefreshHistory();
    final TimetableRefresh refresh = new TimetableRefresh(FEEDS, new GrpcTimetableSource(schedule.channel(), ""),
            TimetableLimits.STANDARD, new SnapshotBuilder(new RaptorJourneyRouter(), TransferPolicy.STANDARD, clock),
            _ -> { }, current, history, clock);

    void publish(VersionId version, int first, int last) {
        SyntheticTimetable timetable = new SyntheticTimetable().in(version);
        for (int offset = first; offset <= last; offset++) {
            timetable.on(SyntheticTimetable.DAY.plusDays(offset)).trip("trip-" + offset, "111",
                    SyntheticTimetable.call("A", "8:00"), SyntheticTimetable.call("B", "8:10"));
        }
        schedule.publish(version, timetable.build(), clock.instant());
    }

    @Override
    public void close() {
        schedule.close();
    }
}
