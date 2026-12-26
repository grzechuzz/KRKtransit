package pl.krktransit.publicapi.application.quality;

import java.time.LocalDate;

public record TargetKey(String tripId, LocalDate serviceDate, int sequence) {}
