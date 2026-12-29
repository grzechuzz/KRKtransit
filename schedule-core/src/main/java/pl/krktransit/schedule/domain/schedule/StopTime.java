package pl.krktransit.schedule.domain.schedule;

import java.util.Objects;

public record StopTime(String tripId, int sequence, String stopId, int arrivalSeconds, int departureSeconds,
                       BoardingType pickup, BoardingType dropOff) {
    public StopTime {
        Objects.requireNonNull(pickup, "pickup");
        Objects.requireNonNull(dropOff, "dropOff");
    }
}
