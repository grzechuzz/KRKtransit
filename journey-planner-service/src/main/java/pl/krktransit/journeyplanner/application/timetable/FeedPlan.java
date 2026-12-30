package pl.krktransit.journeyplanner.application.timetable;

import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;

public sealed interface FeedPlan {
    FeedId feed();

    Optional<LoadedDays> result();

    default boolean changes(Optional<LoadedDays> working) {
        return !result().equals(working);
    }

    static FeedPlan keepOrGiveUp(FeedId feed, Optional<LoadedDays> remaining) {
        return remaining.<FeedPlan>map(Keep::new).orElseGet(() -> new Unavailable(feed));
    }

    record Load(LoadedDays target) implements FeedPlan {
        public Load {
            Objects.requireNonNull(target, "target");
        }

        @Override
        public FeedId feed() {
            return target.current().feed();
        }

        @Override
        public Optional<LoadedDays> result() {
            return Optional.of(target);
        }

        public FeedPlan afterFailure(Optional<LoadedDays> previous) {
            return keepOrGiveUp(feed(),
                    previous.flatMap(loaded -> loaded.keptOn(target.days().keySet(), this::stateWhenMissing)));
        }

        private DayState stateWhenMissing(LocalDate date) {
            return target.days().get(date).state() == DayState.NOT_COVERED ? DayState.NOT_COVERED : DayState.NOT_LOADED;
        }
    }

    record Keep(LoadedDays remaining) implements FeedPlan {
        public Keep {
            Objects.requireNonNull(remaining, "remaining");
        }

        @Override
        public FeedId feed() {
            return remaining.current().feed();
        }

        @Override
        public Optional<LoadedDays> result() {
            return Optional.of(remaining);
        }
    }

    record Unavailable(FeedId feed) implements FeedPlan {
        public Unavailable {
            Objects.requireNonNull(feed, "feed");
        }

        @Override
        public Optional<LoadedDays> result() {
            return Optional.empty();
        }
    }
}
