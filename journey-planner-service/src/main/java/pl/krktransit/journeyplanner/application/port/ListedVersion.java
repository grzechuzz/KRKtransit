package pl.krktransit.journeyplanner.application.port;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

public record ListedVersion(VersionId version, Instant publishedAt, Optional<Instant> availableUntil, State state,
                            Map<LocalDate, Integer> days) {
    public enum State { READY, NOT_READY, NO_CALENDAR, UNKNOWN }

    public ListedVersion {
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(publishedAt, "publishedAt");
        Objects.requireNonNull(availableUntil, "availableUntil");
        Objects.requireNonNull(state, "state");
        days = Collections.unmodifiableMap(new TreeMap<>(days));
    }

    public boolean current() {
        return availableUntil.isEmpty();
    }
}
