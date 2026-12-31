package pl.krktransit.journeyplanner.adapter.outbound.schedule;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import pl.krktransit.journeyplanner.application.port.LineTrips;
import pl.krktransit.journeyplanner.application.port.VersionCatalog;
import pl.krktransit.journeyplanner.domain.timetable.Stop;
import pl.krktransit.journeyplanner.domain.timetable.StopVisit;
import pl.krktransit.journeyplanner.domain.timetable.Trip;
import pl.krktransit.journeyplanner.domain.timetable.TripId;
import pl.krktransit.journeyplanner.domain.timetable.TripTimes;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsResponse;
import pl.krktransit.schedule.contracts.v1.LinePattern;
import pl.krktransit.schedule.contracts.v1.PatternStop;
import pl.krktransit.schedule.contracts.v1.PatternTrip;

final class LinePatternMapper {
    private record Path(List<StopVisit> visits, Optional<String> headsign, Optional<String> shapeId) {
    }

    LineTrips map(GetLinePatternsResponse response, VersionCatalog catalog, VersionCatalog.Line line,
                  Map<String, Set<LocalDate>> serviceDays) {
        Map<String, Set<LocalDate>> days = new LinkedHashMap<>();
        serviceDays.forEach((serviceId, running) -> days.put(serviceId, Set.copyOf(running)));
        Map<String, List<Trip>> trips = new LinkedHashMap<>();
        int skipped = 0;
        for (LinePattern pattern : response.getPatternsList()) {
            Optional<Path> path = path(pattern, catalog);
            for (PatternTrip source : pattern.getTripsList()) {
                Optional<Trip> trip = path.flatMap(shared -> trip(source, shared, catalog, line, days));
                if (trip.isPresent()) {
                    trips.computeIfAbsent(source.getServiceId(), unused -> new ArrayList<>()).add(trip.get());
                } else {
                    skipped++;
                }
            }
        }
        return new LineTrips(trips, skipped);
    }

    private static Optional<Path> path(LinePattern pattern, VersionCatalog catalog) {
        List<StopVisit> visits = new ArrayList<>();
        for (PatternStop source : pattern.getStopsList()) {
            Stop stop = catalog.stops().get(source.getStopId());
            if (stop == null) {
                return Optional.empty();
            }
            visits.add(visit(source, stop));
        }
        if (!Trip.hasIncreasingSequences(visits)) {
            return Optional.empty();
        }
        return Optional.of(new Path(List.copyOf(visits), present(pattern.getHeadsign()),
                present(pattern.getShapeId())));
    }

    private static Optional<String> present(String text) {
        return Optional.of(text).filter(value -> !value.isEmpty());
    }

    private static StopVisit visit(PatternStop source, Stop stop) {
        OptionalInt pickup = source.hasPickupType() ? OptionalInt.of(source.getPickupType()) : OptionalInt.empty();
        OptionalInt dropOff = source.hasDropOffType()
                ? OptionalInt.of(source.getDropOffType()) : OptionalInt.empty();
        return StopVisit.of(source.getStopSequence(), stop, pickup, dropOff);
    }

    private static Optional<Trip> trip(PatternTrip source, Path path, VersionCatalog catalog,
                                       VersionCatalog.Line line, Map<String, Set<LocalDate>> days) {
        int[] arrivals = seconds(source.getArrivalSecondsList());
        int[] departures = source.getDepartureSecondsCount() == 0
                ? arrivals : seconds(source.getDepartureSecondsList());
        if (!usable(source, path, arrivals, departures)) {
            return Optional.empty();
        }
        return Optional.of(new Trip(new TripId(catalog.version(), source.getTripId()), line.number(), path.headsign(),
                path.shapeId(), path.visits(), TripTimes.of(arrivals, departures), requested(source, days)));
    }

    private static boolean usable(PatternTrip source, Path path, int[] arrivals, int[] departures) {
        return !source.getTripId().isBlank() && arrivals.length == path.visits().size()
                && TripTimes.areOrdered(arrivals, departures);
    }

    private static Set<LocalDate> requested(PatternTrip source, Map<String, Set<LocalDate>> days) {
        Set<LocalDate> running = days.get(source.getServiceId());
        if (running == null) {
            throw new IllegalArgumentException("schedule sent a trip of a service that was not asked for");
        }
        return running;
    }

    private static int[] seconds(List<Integer> values) {
        return values.stream().mapToInt(Integer::intValue).toArray();
    }
}
