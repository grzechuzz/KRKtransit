package pl.krktransit.schedule.domain.linepattern;

import java.util.List;
import java.util.Objects;

public record PatternTrip(String tripId, String serviceId, List<Integer> arrivalSeconds,
                          List<Integer> departureSeconds) {
    public PatternTrip {
        Objects.requireNonNull(tripId, "tripId");
        Objects.requireNonNull(serviceId, "serviceId");
        arrivalSeconds = List.copyOf(arrivalSeconds);
        departureSeconds = departureSeconds.equals(arrivalSeconds) ? List.of() : List.copyOf(departureSeconds);
    }
}
