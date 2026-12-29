package pl.krktransit.schedule.domain.linepattern;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class LinePatterns {
    private static final Comparator<PatternTrip> TRIP_ORDER = Comparator.comparing(PatternTrip::tripId);
    private static final Comparator<LinePattern> PATTERN_ORDER =
            Comparator.comparing(pattern -> pattern.trips().getFirst(), TRIP_ORDER);

    private final Map<Key, List<PatternTrip>> groups = new HashMap<>();

    public boolean add(ScheduledTrip trip) {
        if (trip.calls().isEmpty()) return false;
        var key = Key.of(trip);
        boolean created = !groups.containsKey(key);
        groups.computeIfAbsent(key, missing -> new ArrayList<>()).add(patternTrip(trip));
        return created;
    }

    public List<LinePattern> patterns() {
        return groups.entrySet().stream()
                .map(group -> pattern(group.getKey(), group.getValue()))
                .sorted(PATTERN_ORDER)
                .toList();
    }

    private static PatternTrip patternTrip(ScheduledTrip trip) {
        return new PatternTrip(trip.tripId(), trip.serviceId(),
                trip.calls().stream().map(ScheduledTrip.Call::arrivalSeconds).toList(),
                trip.calls().stream().map(ScheduledTrip.Call::departureSeconds).toList());
    }

    private static LinePattern pattern(Key key, List<PatternTrip> trips) {
        return new LinePattern(key.stops(), key.headsign(), key.shapeId(), trips.stream().sorted(TRIP_ORDER).toList());
    }

    private record Key(List<PatternStop> stops, String headsign, String shapeId) {
        private static Key of(ScheduledTrip trip) {
            return new Key(trip.calls().stream().map(ScheduledTrip.Call::stop).toList(),
                    trip.headsign(), trip.shapeId());
        }
    }
}
