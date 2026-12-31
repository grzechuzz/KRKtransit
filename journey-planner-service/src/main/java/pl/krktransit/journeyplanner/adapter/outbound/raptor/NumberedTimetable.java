package pl.krktransit.journeyplanner.adapter.outbound.raptor;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import pl.krktransit.journeyplanner.domain.timetable.Stop;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.domain.timetable.Trip;

final class NumberedTimetable {
    private static final Comparator<Trip> TRIP_ORDER = Comparator.comparing(Trip::feed)
            .thenComparing(trip -> trip.version().hash()).thenComparing(trip -> trip.id().value());

    private final List<Trip> trips;
    private final NavigableSet<LocalDate> days;
    private final Map<StopKey, String> standIds = new HashMap<>();
    private final Map<Stop, String> stopIds = new HashMap<>();

    NumberedTimetable(Timetable timetable) {
        trips = timetable.trips().stream().sorted(TRIP_ORDER).toList();
        days = timetable.days();
        for (StopKey key : timetable.stopKeys()) {
            standIds.put(key, NumberedId.of(standIds.size()));
        }
        for (Stop stop : timetable.stops()) {
            stopIds.put(stop, standIds.get(timetable.keyOf(stop)));
        }
    }

    List<Trip> trips() {
        return trips;
    }

    NavigableSet<LocalDate> days() {
        return days;
    }

    Iterable<String> standIds() {
        return standIds.values();
    }

    Trip trip(String tripId) {
        return trips.get(NumberedId.position(tripId));
    }

    String standId(StopKey key) {
        String id = standIds.get(key);
        if (id == null) {
            throw new IllegalArgumentException("stand is not part of this timetable");
        }
        return id;
    }

    String standId(Stop stop) {
        return stopIds.get(stop);
    }
}
