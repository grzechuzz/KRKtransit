package pl.krktransit.journeyplanner.application.search;

import java.time.Instant;

public record SearchedRange(Instant from, Instant to) {
    public SearchedRange {
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("searched range must not be empty");
        }
    }
}
