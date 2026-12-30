package pl.krktransit.journeyplanner.application.timetable;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;

public final class Readiness {
    public record Assessment(Set<FeedId> readyFeeds) {
        public static final Assessment NOTHING = new Assessment(Set.of());

        public Assessment {
            readyFeeds = Set.copyOf(readyFeeds);
        }

        public boolean serving() {
            return !readyFeeds.isEmpty();
        }

        public boolean ready(FeedId feed) {
            return readyFeeds.contains(feed);
        }
    }

    private final CurrentTimetable current;
    private final Clock clock;

    public Readiness(CurrentTimetable current, Clock clock) {
        this.current = Objects.requireNonNull(current, "current");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Assessment assess() {
        LocalDate today = ServiceDay.onLocalDateOf(clock.instant()).date();
        return current.snapshot().map(snapshot -> loadedOn(snapshot, today)).orElse(Assessment.NOTHING);
    }

    private static Assessment loadedOn(TimetableSnapshot snapshot, LocalDate date) {
        return new Assessment(snapshot.carriers().entrySet().stream()
                .filter(carrier -> carrier.getValue().days().isLoaded(date)).map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet()));
    }
}
