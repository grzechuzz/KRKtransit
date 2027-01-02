package pl.krktransit.journeyplanner.application.search;

import static pl.krktransit.journeyplanner.support.SyntheticTimetable.BUS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.DAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.MOBILIS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.TRAM;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.seconds;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import pl.krktransit.journeyplanner.adapter.outbound.raptor.RaptorJourneyRouter;
import pl.krktransit.journeyplanner.adapter.outbound.schedule.GrpcTimetableSource;
import pl.krktransit.journeyplanner.application.port.RoutingUsage;
import pl.krktransit.journeyplanner.application.port.RoutingView;
import pl.krktransit.journeyplanner.application.timetable.CurrentTimetable;
import pl.krktransit.journeyplanner.application.timetable.RefreshHistory;
import pl.krktransit.journeyplanner.application.timetable.SnapshotBuilder;
import pl.krktransit.journeyplanner.application.timetable.TimetableLimits;
import pl.krktransit.journeyplanner.application.timetable.TimetableRefresh;
import pl.krktransit.journeyplanner.domain.ranking.JourneyCard;
import pl.krktransit.journeyplanner.domain.ranking.Preference;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.RoutingPolicy;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.FakeScheduleService;
import pl.krktransit.journeyplanner.support.MutableClock;
import pl.krktransit.journeyplanner.support.MutableNanoTime;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

final class SearchedPlanner implements AutoCloseable {
    static final List<FeedId> FEEDS = List.of(BUS, MOBILIS, TRAM);
    static final VersionId BUS_VERSION = version(BUS, "bus");
    static final VersionId MOBILIS_VERSION = version(MOBILIS, "mobilis");
    static final VersionId TRAM_VERSION = version(TRAM, "tram");
    static final Duration BUDGET = Duration.ofMillis(1500);

    final FakeScheduleService schedule = new FakeScheduleService();
    final MutableClock clock = new MutableClock(at("0:10"));
    final MutableNanoTime nanoTime = new MutableNanoTime();
    final CurrentTimetable current = new CurrentTimetable();
    final List<Instant> slices = new ArrayList<>();
    Runnable afterSlice = () -> { };
    boolean disconnected;
    private final TimetableRefresh refresh = new TimetableRefresh(FEEDS,
            new GrpcTimetableSource(schedule.channel(), ""), TimetableLimits.STANDARD,
            new SnapshotBuilder((timetable, minimum) -> new ObservedView(
                    new RaptorJourneyRouter().build(timetable, minimum)), TransferPolicy.STANDARD, clock),
            _ -> { }, current, new RefreshHistory(), clock);
    private final JourneySearch search =
            new JourneySearch(FEEDS, current, RoutingPolicy.STANDARD, TransferPolicy.STANDARD, clock);

    static Instant at(String time) {
        return at(DAY, time);
    }

    static Instant at(LocalDate date, String time) {
        return new ServiceDay(date).at(seconds(time));
    }

    static LocalDate[] window() {
        return days(-1, 13);
    }

    static LocalDate[] days(int first, int last) {
        return DAY.plusDays(first).datesUntil(DAY.plusDays(last + 1)).toArray(LocalDate[]::new);
    }

    static SyntheticTimetable timetable(VersionId version, LocalDate... days) {
        return new SyntheticTimetable().in(version).on(days);
    }

    static SearchRequest request(SearchMode mode, String origin, String destination, Instant time) {
        return request(mode, new SearchEndpoint.StopCode(origin), new SearchEndpoint.StopCode(destination), time);
    }

    static SearchRequest request(SearchMode mode, SearchEndpoint origin, SearchEndpoint destination, Instant time) {
        return new SearchRequest(origin, destination, time, mode, 4, Preference.FASTEST);
    }

    static List<String> trips(SearchResult result) {
        return result.cards().stream().map(JourneyCard::journey).map(SearchedPlanner::trips).toList();
    }

    SearchedPlanner publish(VersionId version, SyntheticTimetable timetable) {
        schedule.publish(version, timetable.build());
        return this;
    }

    SearchedPlanner publishBus() {
        return publish(BUS_VERSION, timetable(BUS_VERSION, window())
                .stop("IDLE").trip("direct", "1", call("A", "13:05"), call("B", "13:25")));
    }

    SearchedPlanner publishTram() {
        return publish(TRAM_VERSION, timetable(TRAM_VERSION, window())
                .trip("tram", "50", call("T1", "13:00"), call("T2", "13:30")));
    }

    SearchedPlanner publishMobilis() {
        return publish(MOBILIS_VERSION, timetable(MOBILIS_VERSION, window())
                .trip("mobilis", "304", call("M1", "13:00"), call("M2", "13:30")));
    }

    SearchedPlanner publishAll() {
        return publishBus().publishMobilis().publishTram();
    }

    SearchedPlanner refresh() {
        refresh.runCycle();
        return this;
    }

    SearchResult search(SearchRequest request) {
        return search(request, budget());
    }

    SearchResult search(SearchRequest request, SearchBudget budget) {
        slices.clear();
        return search.search(request, budget);
    }

    SearchBudget budget() {
        return SearchBudget.startingNow(nanoTime, BUDGET, () -> disconnected);
    }

    void exhaustBudgetAfter(int count) {
        afterSlice = () -> {
            if (slices.size() == count) {
                nanoTime.advance(BUDGET);
            }
        };
    }

    @Override
    public void close() {
        schedule.close();
    }

    private static String trips(Journey journey) {
        return String.join("+", journey.rides().stream().map(ride -> ride.trip().id().value()).toList());
    }

    private final class ObservedView implements RoutingView {
        private final RoutingView view;

        private ObservedView(RoutingView view) {
            this.view = view;
        }

        @Override
        public List<Journey> search(SearchMode mode, Set<StopKey> origins, Set<StopKey> destinations, Instant moment,
                                    Duration slice, int maximumTransfers, Duration maximumJourney) {
            List<Journey> found =
                    view.search(mode, origins, destinations, moment, slice, maximumTransfers, maximumJourney);
            slices.add(moment);
            afterSlice.run();
            return found;
        }

        @Override
        public RoutingUsage usage() {
            return view.usage();
        }
    }
}
