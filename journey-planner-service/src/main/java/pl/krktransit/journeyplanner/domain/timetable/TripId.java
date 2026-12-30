package pl.krktransit.journeyplanner.domain.timetable;

import java.util.Objects;

public record TripId(VersionId version, String value) {
    public TripId {
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("trip id must not be blank");
        }
    }
}
