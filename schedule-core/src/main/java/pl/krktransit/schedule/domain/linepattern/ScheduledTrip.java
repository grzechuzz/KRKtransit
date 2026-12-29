package pl.krktransit.schedule.domain.linepattern;

import java.util.List;
import java.util.Objects;

public record ScheduledTrip(String tripId, String serviceId, String headsign, String shapeId, List<Call> calls) {
    public ScheduledTrip {
        Objects.requireNonNull(tripId, "tripId");
        Objects.requireNonNull(serviceId, "serviceId");
        calls = List.copyOf(calls);
    }

    public record Call(PatternStop stop, int arrivalSeconds, int departureSeconds) {
        public Call {
            Objects.requireNonNull(stop, "stop");
        }
    }
}
