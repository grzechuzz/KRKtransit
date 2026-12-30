package pl.krktransit.journeyplanner.domain.routing;

import java.time.Duration;

public record RoutingPolicy(Duration searchRange, Duration slice, Duration maximumJourney, int maximumTransfers) {
    public static final RoutingPolicy STANDARD =
            new RoutingPolicy(Duration.ofHours(2), Duration.ofMinutes(15), Duration.ofHours(4), 4);

    public RoutingPolicy {
        if (!slice.isPositive() || !searchRange.isPositive() || !maximumJourney.isPositive() || maximumTransfers < 0) {
            throw new IllegalArgumentException("search limits must be positive");
        }
        if (!slice.multipliedBy(searchRange.dividedBy(slice)).equals(searchRange)) {
            throw new IllegalArgumentException("search range must be a whole number of slices");
        }
    }

    public int slices() {
        return Math.toIntExact(searchRange.dividedBy(slice));
    }
}
