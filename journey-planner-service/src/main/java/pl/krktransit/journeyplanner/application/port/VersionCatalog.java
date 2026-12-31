package pl.krktransit.journeyplanner.application.port;

import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import pl.krktransit.journeyplanner.domain.timetable.Stop;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

public record VersionCatalog(VersionId version, List<Line> lines, Map<String, Stop> stops,
                             Map<String, Set<LocalDate>> services) {
    public record Line(String routeId, String number) {
        public Line {
            Objects.requireNonNull(routeId, "routeId");
            Objects.requireNonNull(number, "number");
            if (routeId.isBlank() || number.isBlank()) {
                throw new IllegalArgumentException("line needs a route id and a number");
            }
        }
    }

    public VersionCatalog {
        Objects.requireNonNull(version, "version");
        lines = List.copyOf(lines);
        stops = Collections.unmodifiableMap(new LinkedHashMap<>(stops));
        Map<String, Set<LocalDate>> copied = new LinkedHashMap<>();
        services.forEach((serviceId, days) -> copied.put(serviceId, Set.copyOf(days)));
        services = Collections.unmodifiableMap(copied);
    }
}
