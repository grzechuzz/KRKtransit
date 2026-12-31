package pl.krktransit.journeyplanner.application.port;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import pl.krktransit.journeyplanner.domain.timetable.Trip;

public record LineTrips(Map<String, List<Trip>> tripsByService, int skippedTrips) {
    public LineTrips {
        Map<String, List<Trip>> copied = new TreeMap<>();
        tripsByService.forEach((serviceId, trips) -> copied.put(serviceId, List.copyOf(trips)));
        tripsByService = Collections.unmodifiableMap(copied);
        if (skippedTrips < 0) {
            throw new IllegalArgumentException("skipped trips cannot be negative");
        }
    }

    public List<Trip> trips() {
        return tripsByService.values().stream().flatMap(List::stream).toList();
    }
}
