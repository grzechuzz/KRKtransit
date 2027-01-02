package pl.krktransit.journeyplanner.application.timetable;

import java.time.Clock;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import pl.krktransit.journeyplanner.application.port.ListedVersion;
import pl.krktransit.journeyplanner.application.port.TimetableSource;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;

public final class TimetableRefresh {
    private final TimetableSource source;
    private final VersionChoice choice;
    private final RejectedVersions rejected = new RejectedVersions();
    private final FeedLoader loader;
    private final SnapshotBuilder builder;
    private final Consumer<TimetableSnapshot> warmUp;
    private final CurrentTimetable current;
    private final RefreshHistory history;
    private final Clock clock;

    public TimetableRefresh(List<FeedId> feeds, TimetableSource source, TimetableLimits limits,
                            SnapshotBuilder builder, Consumer<TimetableSnapshot> warmUp, CurrentTimetable current,
                            RefreshHistory history, Clock clock) {
        this.source = source;
        this.choice = new VersionChoice(feeds);
        this.loader = new FeedLoader(source, limits, rejected);
        this.builder = builder;
        this.warmUp = warmUp;
        this.current = current;
        this.history = history;
        this.clock = clock;
    }

    public void runCycle() {
        history.failed(attempt(RefreshStage.LISTING, this::listing)
                .flatMap(listing -> attempt(RefreshStage.LOADING, () -> load(listing)))
                .map(this::feedsNotRefreshed)
                .orElseGet(choice::feeds));
    }

    private List<ListedVersion> listing() {
        List<ListedVersion> listing = source.versions();
        history.listed(clock.instant(), listing);
        return listing;
    }

    private Map<FeedId, FeedOutcome> load(List<ListedVersion> listing) {
        Map<FeedId, FeedTimetable> working = working();
        Map<FeedId, LoadedDays> loaded = daysOf(working);
        return loader.load(choice.choose(listing, ServiceWindow.at(clock.instant()), loaded,
                rejected.stillRejected(listing, loaded)), working);
    }

    private Collection<FeedId> feedsNotRefreshed(Map<FeedId, FeedOutcome> outcomes) {
        outcomes.values().forEach(TimetableRefresh::log);
        return replaceIfChanged(timetablesOf(outcomes)) ? feedsFailedIn(outcomes) : choice.feeds();
    }

    private boolean replaceIfChanged(Map<FeedId, FeedTimetable> next) {
        if (daysOf(next).equals(daysOf(working()))) {
            return true;
        }
        Optional<TimetableSnapshot> built = attempt(RefreshStage.BUILDING, () -> builder.build(next));
        built.ifPresent(this::warm);
        built.ifPresent(this::publish);
        return built.isPresent();
    }

    private void warm(TimetableSnapshot snapshot) {
        attempt(RefreshStage.WARMING, () -> {
            warmUp.accept(snapshot);
            return snapshot;
        });
    }

    private void publish(TimetableSnapshot snapshot) {
        attempt(RefreshStage.NOTIFYING, () -> {
            current.replaceWith(snapshot);
            return snapshot;
        });
    }

    private Map<FeedId, FeedTimetable> working() {
        return current.snapshot().map(TimetableSnapshot::carriers).orElseGet(Map::of);
    }

    private static <T> Optional<T> attempt(RefreshStage stage, Supplier<T> step) {
        try {
            return Optional.of(step.get());
        } catch (RuntimeException failure) {
            RefreshFailureLog.write(stage, failure);
            return Optional.empty();
        }
    }

    private static void log(FeedOutcome outcome) {
        outcome.failure().ifPresent(failure -> RefreshFailureLog.write(RefreshStage.LOADING, failure));
        outcome.skippedOlder().forEach(failure -> RefreshFailureLog.write(RefreshStage.OLDER_VERSION, failure));
    }

    private static Map<FeedId, FeedTimetable> timetablesOf(Map<FeedId, FeedOutcome> outcomes) {
        Map<FeedId, FeedTimetable> timetables = new LinkedHashMap<>();
        outcomes.forEach((feed, outcome) -> outcome.timetable().ifPresent(set -> timetables.put(feed, set)));
        return timetables;
    }

    private static Map<FeedId, LoadedDays> daysOf(Map<FeedId, FeedTimetable> timetables) {
        return timetables.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> entry.getValue().days()));
    }

    private static List<FeedId> feedsFailedIn(Map<FeedId, FeedOutcome> outcomes) {
        return outcomes.entrySet().stream().filter(entry -> entry.getValue().failure().isPresent())
                .map(Map.Entry::getKey).toList();
    }
}
