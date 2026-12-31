package pl.krktransit.journeyplanner.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import pl.krktransit.journeyplanner.domain.routing.Ride;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.BoardingRule;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.GeoPoint;
import pl.krktransit.journeyplanner.domain.timetable.Stop;
import pl.krktransit.journeyplanner.domain.timetable.StopVisit;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.domain.timetable.Trip;
import pl.krktransit.journeyplanner.domain.timetable.TripId;
import pl.krktransit.journeyplanner.domain.timetable.TripTimes;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

public final class SyntheticTimetable {
    public static final FeedId BUS = new FeedId("krakow", "mpk-bus");
    public static final FeedId MOBILIS = new FeedId("krakow", "mobilis-bus");
    public static final FeedId TRAM = new FeedId("krakow", "mpk-tram");
    public static final LocalDate DAY = LocalDate.of(2027, 1, 12);

    private final Map<List<String>, Stop> stops = new LinkedHashMap<>();
    private final List<Trip> trips = new ArrayList<>();
    private VersionId version = version(BUS, "current");
    private Set<LocalDate> days = Set.of(DAY);

    public record Call(String stopId, int arrival, int departure, Integer sequence, BoardingRule boarding,
                       BoardingRule alighting) {
        public Call boarding(BoardingRule rule) {
            return new Call(stopId, arrival, departure, sequence, rule, alighting);
        }

        public Call alighting(BoardingRule rule) {
            return new Call(stopId, arrival, departure, sequence, boarding, rule);
        }

        public Call sequence(int number) {
            return new Call(stopId, arrival, departure, number, boarding, alighting);
        }
    }

    public static Call call(String stopId, String time) {
        return call(stopId, time, time);
    }

    public static Call call(String stopId, String arrival, String departure) {
        return new Call(stopId, seconds(arrival), seconds(departure), null, BoardingRule.ALLOWED, BoardingRule.ALLOWED);
    }

    public static int seconds(String time) {
        String[] parts = time.split(":");
        int minutes = Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
        return minutes * 60 + (parts.length > 2 ? Integer.parseInt(parts[2]) : 0);
    }

    public static VersionId version(FeedId feed, String label) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(label.getBytes(StandardCharsets.UTF_8));
            return new VersionId(feed, HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public SyntheticTimetable in(VersionId next) {
        version = next;
        return this;
    }

    public SyntheticTimetable on(LocalDate... dates) {
        days = Set.of(dates);
        return this;
    }

    public SyntheticTimetable stop(String stopId) {
        return stop(stopId, stopId);
    }

    public SyntheticTimetable stop(String stopId, String code) {
        return stop(new Stop(version, stopId, Optional.of(code), "Stop " + stopId, Optional.empty(),
                Optional.of(new GeoPoint(50.06, 19.94))));
    }

    public SyntheticTimetable stop(Stop stop) {
        stops.put(List.of(stop.version().feed().name(), stop.version().hash(), stop.stopId()), stop);
        return this;
    }

    public SyntheticTimetable trip(String tripId, String line, Call... calls) {
        List<StopVisit> visits = new ArrayList<>();
        int sequence = 0;
        for (Call call : calls) {
            sequence = call.sequence() == null ? sequence + 1 : call.sequence();
            visits.add(new StopVisit(sequence, registered(call.stopId()), call.boarding(), call.alighting()));
        }
        TripTimes times = TripTimes.of(Arrays.stream(calls).mapToInt(Call::arrival).toArray(),
                Arrays.stream(calls).mapToInt(Call::departure).toArray());
        return add(new Trip(new TripId(version, tripId), line, Optional.of("To " + calls[calls.length - 1].stopId()),
                Optional.of("shape-" + line), visits, times, days));
    }

    public SyntheticTimetable add(Trip trip) {
        trips.add(trip);
        return this;
    }

    public Timetable build() {
        return new Timetable(stops.values(), trips);
    }

    public static Trip find(Timetable timetable, String tripId) {
        List<Trip> found = timetable.trips().stream().filter(trip -> trip.id().value().equals(tripId)).toList();
        if (found.size() != 1) {
            throw new IllegalArgumentException("expected one trip " + tripId + " but found " + found.size());
        }
        return found.getFirst();
    }

    public static Ride ride(Trip trip, LocalDate date, String fromStopId, String toStopId) {
        int boarding = position(trip, fromStopId, 0);
        return new Ride(trip, new ServiceDay(date), boarding, position(trip, toStopId, boarding + 1));
    }

    private static int position(Trip trip, String stopId, int from) {
        for (int index = from; index < trip.visits().size(); index++) {
            if (trip.visits().get(index).stop().stopId().equals(stopId)) {
                return index;
            }
        }
        throw new IllegalArgumentException("trip " + trip.id().value() + " does not call at " + stopId);
    }

    private Stop registered(String stopId) {
        List<String> identity = List.of(version.feed().name(), version.hash(), stopId);
        if (!stops.containsKey(identity)) {
            stop(stopId);
        }
        return stops.get(identity);
    }
}
