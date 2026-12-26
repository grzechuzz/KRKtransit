package pl.krktransit.publicapi.application.quality;

import java.time.Instant;
import java.time.LocalDate;

public record ObservedArrival(String tripId, LocalDate serviceDate, int sequence, Instant eventTime, boolean estimated) {
    public TargetKey target() { return new TargetKey(tripId, serviceDate, sequence); }
}
