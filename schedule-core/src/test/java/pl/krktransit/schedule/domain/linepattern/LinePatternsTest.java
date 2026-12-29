package pl.krktransit.schedule.domain.linepattern;

import static org.junit.jupiter.api.Assertions.*;
import static pl.krktransit.schedule.domain.schedule.BoardingType.PHONE_AGENCY;
import static pl.krktransit.schedule.domain.schedule.BoardingType.REGULAR;
import static pl.krktransit.schedule.domain.schedule.BoardingType.UNAVAILABLE;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import pl.krktransit.schedule.domain.schedule.BoardingType;

class LinePatternsTest {
    @Test
    void groupsEqualTripsInAStableOrder() {
        var first = trip("t1", call(1, "A", 100), call(2, "B", 200));
        var other = trip("t2", call(1, "C", 100), call(2, "D", 200));
        var later = trip("t3", call(1, "A", 300), call(2, "B", 400));
        var patterns = new LinePatterns();

        assertTrue(patterns.add(later));
        assertTrue(patterns.add(other));
        assertFalse(patterns.add(first));
        assertFalse(patterns.add(trip("t0")));

        assertEquals(List.of(List.of("t1", "t3"), List.of("t2")), tripIds(patterns.patterns()));
        assertEquals(patterns.patterns(), group(first, other, later));
    }

    @Test
    void separatesTripsByHeadsignShapeAndBoardingRules() {
        var result = group(
                trip("t1", "weekday", null, null, call(1, "A", 100)),
                trip("t2", "weekday", "", null, call(1, "A", 100)),
                trip("t3", "weekday", "Centrum", null, call(1, "A", 100)),
                trip("t4", "weekday", null, "", call(1, "A", 100)),
                trip("t5", "weekday", null, "shape", call(1, "A", 100)),
                trip("t6", call(1, "A", PHONE_AGENCY, REGULAR, 100, 100)),
                trip("t7", call(1, "A", REGULAR, UNAVAILABLE, 100, 100)),
                trip("t8", call(2, "A", 100)));

        assertEquals(8, result.size());
        assertNull(result.get(0).headsign());
        assertEquals("", result.get(1).headsign());
        assertNull(result.get(0).shapeId());
        assertEquals("", result.get(3).shapeId());
    }

    @Test
    void keepsOwnTripServiceArrivalsAndDepartures() {
        var result = group(
                trip("t1", "weekday", "Centrum", "shape", call(1, "A", 100, 110), call(2, "B", 200, 220)),
                trip("t2", "sunday", "Centrum", "shape", call(1, "A", 500, 505), call(2, "B", 650, 660)));

        assertEquals(1, result.size());
        assertEquals(List.of(
                new PatternTrip("t1", "weekday", List.of(100, 200), List.of(110, 220)),
                new PatternTrip("t2", "sunday", List.of(500, 650), List.of(505, 660))), result.getFirst().trips());
    }

    @Test
    void differentDeparturesOfOneTripDoNotAffectOthers() {
        var result = group(
                trip("t1", call(1, "A", 100), call(2, "B", 200)),
                trip("t2", call(1, "A", 300), call(2, "B", 400, 430)),
                trip("t3", call(1, "A", 500), call(2, "B", 600)));

        var trips = result.getFirst().trips();
        assertEquals(List.of(), trips.get(0).departureSeconds());
        assertEquals(List.of(300, 430), trips.get(1).departureSeconds());
        assertEquals(List.of(), trips.get(2).departureSeconds());
    }

    @Test
    void omitsDeparturesOnlyWhenAllEqualArrivals() {
        var result = group(
                trip("t1", call(1, "A", 100), call(2, "B", 200), call(3, "C", 300)),
                trip("t2", call(1, "A", 100), call(2, "B", 200), call(3, "C", 300, 301)));

        var trips = result.getFirst().trips();
        assertEquals(List.of(100, 200, 300), trips.get(0).arrivalSeconds());
        assertEquals(List.of(), trips.get(0).departureSeconds());
        assertEquals(List.of(100, 200, 301), trips.get(1).departureSeconds());
    }

    @Test
    void keepsBothPositionsOfAStopVisitedTwiceInALoop() {
        var result = group(trip("t1",
                call(1, "A", REGULAR, UNAVAILABLE, 100, 100),
                call(2, "B", 200),
                call(3, "A", UNAVAILABLE, REGULAR, 300, 300)));

        assertEquals(List.of(
                new PatternStop(1, "A", REGULAR, UNAVAILABLE),
                new PatternStop(2, "B", REGULAR, REGULAR),
                new PatternStop(3, "A", UNAVAILABLE, REGULAR)), result.getFirst().stops());
        assertEquals(List.of(100, 200, 300), result.getFirst().trips().getFirst().arrivalSeconds());
    }

    @Test
    void keepsTheSameStopRepeatedConsecutively() {
        var result = group(
                trip("t1", call(1, "A", 100), call(2, "A", 160, 170), call(3, "B", 200)),
                trip("t2", call(1, "A", 100), call(3, "B", 200)));

        assertEquals(2, result.size());
        assertEquals(List.of("A", "A", "B"), result.getFirst().stops().stream().map(PatternStop::stopId).toList());
        assertEquals(List.of(100, 160, 200), result.getFirst().trips().getFirst().arrivalSeconds());
        assertEquals(List.of(100, 170, 200), result.getFirst().trips().getFirst().departureSeconds());
    }

    @Test
    void rebuildsEveryStopTimeFromPatterns() {
        var input = List.of(
                trip("night", "friday", "Loop", "s1",
                        call(3, "A", 86_390, 86_400), call(7, "B", 86_460),
                        call(9, "B", PHONE_AGENCY, UNAVAILABLE, 86_520, 86_580), call(12, "A", 90_005)),
                trip("later", "saturday", "Loop", "s1",
                        call(3, "A", 93_600), call(7, "B", 93_700),
                        call(9, "B", PHONE_AGENCY, UNAVAILABLE, 93_800, 93_800), call(12, "A", 100_800)),
                trip("short", "friday", null, null, call(1, "A", 0), call(2, "C", 172_800, 172_900)));

        var result = group(input.toArray(ScheduledTrip[]::new));

        assertEquals(rows(input), rows(rebuild(result)));
    }

    private static List<ScheduledTrip> rebuild(List<LinePattern> patterns) {
        var trips = new ArrayList<ScheduledTrip>();
        for (var pattern : patterns) {
            for (var trip : pattern.trips()) {
                var departures = trip.departureSeconds().isEmpty() ? trip.arrivalSeconds() : trip.departureSeconds();
                var calls = new ArrayList<ScheduledTrip.Call>();
                for (int index = 0; index < pattern.stops().size(); index++) {
                    calls.add(new ScheduledTrip.Call(pattern.stops().get(index),
                            trip.arrivalSeconds().get(index), departures.get(index)));
                }
                trips.add(new ScheduledTrip(trip.tripId(), trip.serviceId(), pattern.headsign(), pattern.shapeId(), calls));
            }
        }
        return trips;
    }

    private static List<String> rows(List<ScheduledTrip> trips) {
        return trips.stream().flatMap(trip -> trip.calls().stream().map(call -> String.join("|",
                trip.tripId(), trip.serviceId(), trip.headsign(), trip.shapeId(), call.toString())))
                .sorted().toList();
    }

    private static List<LinePattern> group(ScheduledTrip... trips) {
        var patterns = new LinePatterns();
        Arrays.stream(trips).forEach(patterns::add);
        return patterns.patterns();
    }

    private static List<List<String>> tripIds(List<LinePattern> patterns) {
        return patterns.stream().map(pattern -> pattern.trips().stream().map(PatternTrip::tripId).toList()).toList();
    }

    private static ScheduledTrip trip(String tripId, ScheduledTrip.Call... calls) {
        return trip(tripId, "weekday", "Centrum", "shape", calls);
    }

    private static ScheduledTrip trip(String tripId, String serviceId, String headsign, String shapeId,
                                      ScheduledTrip.Call... calls) {
        return new ScheduledTrip(tripId, serviceId, headsign, shapeId, List.of(calls));
    }

    private static ScheduledTrip.Call call(int sequence, String stopId, int arrival) {
        return call(sequence, stopId, arrival, arrival);
    }

    private static ScheduledTrip.Call call(int sequence, String stopId, int arrival, int departure) {
        return call(sequence, stopId, REGULAR, REGULAR, arrival, departure);
    }

    private static ScheduledTrip.Call call(int sequence, String stopId, BoardingType pickup, BoardingType dropOff,
                                           int arrival, int departure) {
        return new ScheduledTrip.Call(new PatternStop(sequence, stopId, pickup, dropOff), arrival, departure);
    }
}
