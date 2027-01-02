package pl.krktransit.journeyplanner.application.search;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

public record SearchBudget(LongSupplier nanoTime, long deadline, BooleanSupplier callerGone) {
    public SearchBudget {
        Objects.requireNonNull(nanoTime, "nanoTime");
        Objects.requireNonNull(callerGone, "callerGone");
    }

    public static SearchBudget startingNow(LongSupplier nanoTime, Duration allowed, BooleanSupplier callerGone) {
        return new SearchBudget(nanoTime, nanoTime.getAsLong() + allowed.toNanos(), callerGone);
    }

    public Optional<Interruption> interruption() {
        if (callerGone.getAsBoolean()) {
            return Optional.of(Interruption.CALLER_GONE);
        }
        return isPastDeadline() ? Optional.of(Interruption.TIME_LIMIT) : Optional.empty();
    }

    private boolean isPastDeadline() {
        return nanoTime.getAsLong() - deadline >= 0;
    }
}
