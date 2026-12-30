package pl.krktransit.journeyplanner.application.timetable;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import pl.krktransit.journeyplanner.adapter.outbound.schedule.GrpcTimetableSource;
import pl.krktransit.journeyplanner.application.port.ListedVersion;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.domain.timetable.Trip;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.FakeScheduleService;
import pl.krktransit.journeyplanner.support.FakeScheduleService.Method;
import pl.krktransit.journeyplanner.support.FakeScheduleService.Request;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

final class LoadingCycle implements AutoCloseable {
    static final FeedId BUS = SyntheticTimetable.BUS;
    static final FeedId MOBILIS = SyntheticTimetable.MOBILIS;
    static final FeedId TRAM = SyntheticTimetable.TRAM;
    static final LocalDate TODAY = SyntheticTimetable.DAY;

    final FakeScheduleService schedule = new FakeScheduleService();
    private final GrpcTimetableSource source = new GrpcTimetableSource(schedule.channel(), "");
    private final VersionChoice choice = new VersionChoice(List.of(BUS, MOBILIS, TRAM));
    private final RejectedVersions rejected = new RejectedVersions();
    private final FeedLoader loader;
    private Map<FeedId, FeedTimetable> working = Map.of();

    LoadingCycle(TimetableLimits limits) {
        loader = new FeedLoader(source, limits, rejected);
    }

    static Timetable daily(VersionId version, int first, int last, String... lines) {
        SyntheticTimetable timetable = new SyntheticTimetable().in(version);
        for (String line : lines) {
            for (int offset = first; offset <= last; offset++) {
                timetable.on(TODAY.plusDays(offset)).trip("trip-" + line + "-" + offset, line,
                        SyntheticTimetable.call("A", "8:00"), SyntheticTimetable.call("B", "8:10"));
            }
        }
        return timetable.build();
    }

    void publish(VersionId version, int first, int last, String... lines) {
        schedule.publish(version, daily(version, first, last, lines));
    }

    Map<FeedId, FeedOutcome> run() {
        return runOn(TODAY);
    }

    Map<FeedId, FeedOutcome> runOn(LocalDate today) {
        schedule.forgetRequests();
        List<ListedVersion> listing = source.versions();
        Map<FeedId, LoadedDays> loaded = working.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().days()));
        Map<FeedId, FeedPlan> plans = choice.choose(listing, new ServiceWindow(today), loaded,
                rejected.stillRejected(listing, loaded));
        Map<FeedId, FeedOutcome> outcomes = loader.load(plans, working);
        working = new LinkedHashMap<>();
        outcomes.forEach((feed, outcome) -> outcome.timetable().ifPresent(set -> working.put(feed, set)));
        return outcomes;
    }

    FeedTimetable working(FeedId feed) {
        return working.get(feed);
    }

    boolean works(FeedId feed) {
        return working.containsKey(feed);
    }

    List<String> workingTrips(FeedId feed) {
        return working(feed).trips().stream().map(LoadingCycle::name).sorted().toList();
    }

    List<Request> reads(VersionId version) {
        return schedule.requests().stream().filter(request -> request.method() != Method.LIST)
                .filter(request -> request.feed().equals(version.feed().name())
                        && request.hash().equals(version.hash())).toList();
    }

    List<Request> lineReads(VersionId version) {
        return reads(version).stream().filter(request -> request.method() == Method.PATTERNS).toList();
    }

    @Override
    public void close() {
        schedule.close();
    }

    private static String name(Trip trip) {
        return trip.id().value();
    }
}
