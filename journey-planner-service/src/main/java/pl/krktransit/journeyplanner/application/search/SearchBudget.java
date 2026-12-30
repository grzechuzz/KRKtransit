package pl.krktransit.journeyplanner.application.search;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.function.BooleanSupplier;

public record SearchBudget(Clock clock, Instant deadline, BooleanSupplier callerGone) {
    public SearchBudget {
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(deadline, "deadline");
        Objects.requireNonNull(callerGone, "callerGone");
    }

    public static SearchBudget startingNow(Clock clock, Duration allowed, BooleanSupplier callerGone) {
        return new SearchBudget(clock, clock.instant().plus(allowed), callerGone);
    }

    public boolean isSpent() {
        return callerGone.getAsBoolean() || !clock.instant().isBefore(deadline);
    }
}
