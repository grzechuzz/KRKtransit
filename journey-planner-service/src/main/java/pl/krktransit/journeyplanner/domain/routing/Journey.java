package pl.krktransit.journeyplanner.domain.routing;

import java.time.Instant;
import java.util.List;

public record Journey(List<Ride> rides) {
    public Journey {
        rides = List.copyOf(rides);
        if (rides.isEmpty()) {
            throw new IllegalArgumentException("journey needs at least one ride");
        }
    }

    public Instant departure() {
        return rides.getFirst().departure();
    }

    public Instant arrival() {
        return rides.getLast().arrival();
    }

    public int transfers() {
        return rides.size() - 1;
    }
}
