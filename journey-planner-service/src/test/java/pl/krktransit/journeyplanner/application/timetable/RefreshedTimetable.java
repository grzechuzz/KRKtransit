package pl.krktransit.journeyplanner.application.timetable;

import static pl.krktransit.journeyplanner.support.SyntheticTimetable.seconds;

import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import pl.krktransit.journeyplanner.adapter.outbound.schedule.GrpcTimetableSource;
import pl.krktransit.journeyplanner.application.port.JourneyRouter;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.FakeScheduleService;
import pl.krktransit.journeyplanner.support.FakeScheduleService.Method;
import pl.krktransit.journeyplanner.support.FakeScheduleService.Request;
import pl.krktransit.journeyplanner.support.MutableClock;

final class RefreshedTimetable implements AutoCloseable {
    static final List<FeedId> FEEDS = List.of(LoadingCycle.BUS, LoadingCycle.MOBILIS, LoadingCycle.TRAM);

    final FakeScheduleService schedule = new FakeScheduleService();
    final MutableClock clock = new MutableClock(new ServiceDay(LoadingCycle.TODAY).at(seconds("12:00")));
    final CurrentTimetable current = new CurrentTimetable();
    final RefreshHistory history = new RefreshHistory();
    final TimetableRefresh refresh;

    RefreshedTimetable(JourneyRouter router) {
        this(router, _ -> { });
    }

    RefreshedTimetable(JourneyRouter router, Consumer<TimetableSnapshot> warmUp) {
        refresh = new TimetableRefresh(FEEDS, new GrpcTimetableSource(schedule.channel(), ""),
                TimetableLimits.STANDARD, new SnapshotBuilder(router, TransferPolicy.STANDARD, clock), warmUp,
                current, history, clock);
    }

    void publish(VersionId version, int first, int last, String... lines) {
        schedule.publish(version, LoadingCycle.daily(version, first, last, lines));
    }

    void nextDay() {
        clock.advance(Duration.ofDays(1));
    }

    TimetableSnapshot refreshed() {
        refresh.runCycle();
        return snapshot();
    }

    TimetableSnapshot snapshot() {
        return current.snapshot().orElseThrow();
    }

    List<Integer> drainedFailures() {
        return FEEDS.stream().map(history::drainFailures).toList();
    }

    Stream<Request> reads() {
        return schedule.requests().stream().filter(request -> request.method() != Method.LIST);
    }

    @Override
    public void close() {
        schedule.close();
    }
}
