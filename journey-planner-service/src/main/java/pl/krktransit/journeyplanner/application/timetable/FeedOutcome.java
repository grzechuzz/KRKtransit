package pl.krktransit.journeyplanner.application.timetable;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record FeedOutcome(Optional<FeedTimetable> timetable, Optional<RuntimeException> failure,
                          List<RuntimeException> skippedOlder) {
    public FeedOutcome {
        Objects.requireNonNull(timetable, "timetable");
        Objects.requireNonNull(failure, "failure");
        skippedOlder = List.copyOf(skippedOlder);
    }

    static FeedOutcome unchanged(Optional<FeedTimetable> timetable) {
        return new FeedOutcome(timetable, Optional.empty(), List.of());
    }
}
