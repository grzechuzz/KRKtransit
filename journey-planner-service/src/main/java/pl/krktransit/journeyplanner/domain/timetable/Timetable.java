package pl.krktransit.journeyplanner.domain.timetable;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public final class Timetable {
    private final List<Stop> stops;
    private final List<Trip> trips;
    private final Map<Stop, StopKey> keys;
    private final List<StopKey> stopKeys;

    public Timetable(Collection<Stop> stops, Collection<Trip> trips) {
        this.stops = List.copyOf(stops);
        this.trips = List.copyOf(trips);
        this.keys = StopKeys.assign(this.stops);
        this.stopKeys = keys.values().stream().distinct().sorted().toList();
        requireKnownStops();
    }

    public List<Stop> stops() {
        return stops;
    }

    public List<Trip> trips() {
        return trips;
    }

    public List<StopKey> stopKeys() {
        return stopKeys;
    }

    public StopKey keyOf(Stop stop) {
        return Objects.requireNonNull(keys.get(stop), "stop is not part of this timetable");
    }

    public Set<StopKey> keysWithCode(String code) {
        return keysOfStops(stop -> stop.code().filter(code::equals).isPresent());
    }

    public Set<StopKey> keysInGroup(String group) {
        return keysOfStops(stop -> stop.group().filter(group::equals).isPresent());
    }

    public NavigableSet<LocalDate> days() {
        NavigableSet<LocalDate> days = trips.stream().map(Trip::days).flatMap(Set::stream)
                .collect(Collectors.toCollection(TreeSet::new));
        return Collections.unmodifiableNavigableSet(days);
    }

    private Set<StopKey> keysOfStops(Predicate<Stop> matching) {
        return stops.stream().filter(matching).map(keys::get).collect(Collectors.toUnmodifiableSet());
    }

    private void requireKnownStops() {
        for (Trip trip : trips) {
            for (StopVisit visit : trip.visits()) {
                if (!keys.containsKey(visit.stop())) {
                    throw new IllegalArgumentException("trip calls at a stop outside the timetable");
                }
            }
        }
    }
}
