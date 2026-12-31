package pl.krktransit.journeyplanner.bootstrap;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;
import pl.krktransit.journeyplanner.application.port.RoutingView;
import pl.krktransit.journeyplanner.application.search.SearchLoad;
import pl.krktransit.journeyplanner.application.timetable.CurrentTimetable;
import pl.krktransit.journeyplanner.application.timetable.FailureSite;
import pl.krktransit.journeyplanner.application.timetable.FeedTimetable;
import pl.krktransit.journeyplanner.application.timetable.Readiness;
import pl.krktransit.journeyplanner.application.timetable.RefreshHistory;
import pl.krktransit.journeyplanner.application.timetable.TimetableLimits;
import pl.krktransit.journeyplanner.application.timetable.TimetableSize;
import pl.krktransit.journeyplanner.application.timetable.TimetableSnapshot;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;

final class HealthReport {
    private static final System.Logger LOG = System.getLogger(HealthReport.class.getName());
    private final List<FeedId> feeds;
    private final CurrentTimetable current;
    private final RefreshHistory history;
    private final Supplier<SearchLoad> load;
    private final Supplier<Readiness.Assessment> readiness;
    private final TimetableLimits limits;
    private final Clock clock;

    HealthReport(List<FeedId> feeds, CurrentTimetable current, RefreshHistory history, Supplier<SearchLoad> load,
                 Supplier<Readiness.Assessment> readiness, TimetableLimits limits, Clock clock) {
        this.feeds = List.copyOf(feeds);
        this.current = current;
        this.history = history;
        this.load = load;
        this.readiness = readiness;
        this.limits = limits;
        this.clock = clock;
    }

    List<String> lines() {
        Instant now = clock.instant();
        Optional<TimetableSnapshot> snapshot = current.snapshot();
        Readiness.Assessment assessment = readiness.get();
        Stream<Supplier<String>> planner = Stream.of(() -> plannerLine(snapshot, assessment));
        Stream<Supplier<String>> data = feeds.stream()
                .map(feed -> () -> dataLine(feed, snapshot, assessment, now));
        return Stream.concat(planner, data).flatMap(line -> built(line).stream()).toList();
    }

    private String plannerLine(Optional<TimetableSnapshot> snapshot, Readiness.Assessment assessment) {
        TimetableSize size = snapshot.stream().flatMap(loaded -> loaded.carriers().values().stream())
                .map(FeedTimetable::size).reduce(TimetableSize.NONE, TimetableSize::plus);
        return PlannerHealthLine.format(assessment.serving(), load.get(),
                snapshot.flatMap(TimetableSnapshot::routing).map(RoutingView::usage), size, limits);
    }

    private String dataLine(FeedId feed, Optional<TimetableSnapshot> snapshot, Readiness.Assessment assessment,
                            Instant now) {
        return DataHealthLine.format(feed, assessment.ready(feed),
                snapshot.map(loaded -> loaded.carriers().get(feed)), history, now);
    }

    private static Optional<String> built(Supplier<String> line) {
        try {
            return Optional.of(line.get());
        } catch (RuntimeException failure) {
            FailureSite site = FailureSite.of(failure);
            LOG.log(System.Logger.Level.WARNING,
                    "Health line failed: exception=" + site.type() + " at=" + site.place());
            return Optional.empty();
        }
    }
}
