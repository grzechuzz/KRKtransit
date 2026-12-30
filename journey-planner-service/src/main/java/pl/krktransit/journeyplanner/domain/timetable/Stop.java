package pl.krktransit.journeyplanner.domain.timetable;

import java.util.Objects;
import java.util.Optional;

public record Stop(VersionId version, String stopId, Optional<String> code, String name, Optional<String> description,
                   Optional<GeoPoint> point) {
    private static final char GROUP_SEPARATOR = '-';

    public Stop {
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(stopId, "stopId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(point, "point");
        code = code.filter(value -> !value.isEmpty());
        description = description.filter(value -> !value.isEmpty());
        if (stopId.isBlank()) {
            throw new IllegalArgumentException("stop id must not be blank");
        }
    }

    public Optional<String> group() {
        return code.map(Stop::groupOf);
    }

    private static String groupOf(String code) {
        int separator = code.indexOf(GROUP_SEPARATOR);
        return separator < 0 ? code : code.substring(0, separator);
    }
}
