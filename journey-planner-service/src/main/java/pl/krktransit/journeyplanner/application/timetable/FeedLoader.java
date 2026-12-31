package pl.krktransit.journeyplanner.application.timetable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import pl.krktransit.journeyplanner.application.port.TimetableSource;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;

public final class FeedLoader {
    private final VersionLoader versions;
    private final RejectedVersions rejected;

    public FeedLoader(TimetableSource source, TimetableLimits limits, RejectedVersions rejected) {
        this.versions = new VersionLoader(source, limits);
        this.rejected = rejected;
    }

    public Map<FeedId, FeedOutcome> load(Map<FeedId, FeedPlan> plans, Map<FeedId, FeedTimetable> working) {
        Map<FeedId, FeedOutcome> outcomes = new LinkedHashMap<>();
        plans.forEach((feed, plan) -> outcomes.put(feed,
                FeedOutcome.unchanged(withoutLoading(plan, Optional.ofNullable(working.get(feed))))));
        plans.forEach((feed, plan) -> {
            Optional<FeedTimetable> previous = Optional.ofNullable(working.get(feed));
            if (plan instanceof FeedPlan.Load(LoadedDays target) && plan.changes(previous.map(FeedTimetable::days))) {
                outcomes.put(feed, loaded(target, previous, outcomes));
            }
        });
        return Collections.unmodifiableMap(outcomes);
    }

    private static Optional<FeedTimetable> withoutLoading(FeedPlan plan, Optional<FeedTimetable> previous) {
        Optional<LoadedDays> days = previous.map(FeedTimetable::days);
        return switch (plan) {
            case FeedPlan.Keep(LoadedDays remaining) -> previous.map(timetable -> timetable.reducedTo(remaining));
            case FeedPlan.Unavailable unavailable -> Optional.empty();
            case FeedPlan.Load load when !load.changes(days) -> previous;
            case FeedPlan.Load load -> withoutLoading(load.afterFailure(days), previous);
        };
    }

    private FeedOutcome loaded(LoadedDays target, Optional<FeedTimetable> previous,
                               Map<FeedId, FeedOutcome> outcomes) {
        FeedId feed = target.current().feed();
        Map<FeedId, FeedTimetable> next = next(outcomes);
        Optional<FeedTimetable> fallback = Optional.ofNullable(next.remove(feed));
        TimetableSize others = next.values().stream().map(FeedTimetable::size)
                .reduce(TimetableSize.NONE, TimetableSize::plus);
        Map<FeedId, LoadedDays> otherDays = next.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().days()));
        return new FeedAssembly(versions, rejected, previous, otherDays, others).load(target, fallback);
    }

    private static Map<FeedId, FeedTimetable> next(Map<FeedId, FeedOutcome> outcomes) {
        Map<FeedId, FeedTimetable> next = new LinkedHashMap<>();
        outcomes.forEach((feed, outcome) -> outcome.timetable().ifPresent(set -> next.put(feed, set)));
        return next;
    }
}
