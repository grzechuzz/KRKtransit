package pl.krktransit.journeyplanner.adapter.outbound.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.BUS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.DAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.application.port.LineTrips;
import pl.krktransit.journeyplanner.application.port.VersionCatalog;
import pl.krktransit.journeyplanner.domain.timetable.BoardingRule;
import pl.krktransit.journeyplanner.domain.timetable.Stop;
import pl.krktransit.journeyplanner.domain.timetable.StopVisit;
import pl.krktransit.journeyplanner.domain.timetable.Trip;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsResponse;
import pl.krktransit.schedule.contracts.v1.LinePattern;
import pl.krktransit.schedule.contracts.v1.PatternStop;
import pl.krktransit.schedule.contracts.v1.PatternTrip;

class LinePatternMapperTest {
    private static final VersionId VERSION = version(BUS, "current");
    private static final VersionCatalog.Line LINE = new VersionCatalog.Line("route-111", "111");

    private final LinePatternMapper mapper = new LinePatternMapper();
    private final Map<String, Set<LocalDate>> services = Map.of("weekday", Set.of(DAY));
    private final VersionCatalog catalog = new VersionCatalog(VERSION, List.of(LINE), stops("A", "B", "C"), services);

    @Test
    void emptyDeparturesEqualArrivalsAndTripsShareVisitsAndDays() {
        var pattern = pattern(stop(1, "A"), stop(5, "B").toBuilder().setPickupType(3).clearDropOffType().build())
                .setHeadsign("Centre").addTrips(trip("first", List.of(100, 200), List.of()))
                .addTrips(trip("second", List.of(300, 400), List.of(310, 400)));

        LineTrips lineTrips = map(pattern.build());

        List<Trip> trips = lineTrips.tripsByService().get("weekday");
        assertThat(trips).extracting(trip -> trip.id().value()).containsExactly("first", "second");
        Trip first = trips.getFirst();
        assertThat(first.times().departure(0)).isEqualTo(100);
        assertThat(first.times().departure(1)).isEqualTo(200);
        assertThat(trips.getLast().times().departure(0)).isEqualTo(310);
        assertThat(first.line()).isEqualTo("111");
        assertThat(first.headsign()).contains("Centre");
        assertThat(first.shapeId()).isEqualTo(Optional.empty());
        assertThat(first.visits()).extracting(StopVisit::stopSequence).containsExactly(1, 5);
        assertThat(first.visits().getLast().boarding()).isEqualTo(BoardingRule.ON_REQUEST);
        assertThat(first.visits().getLast().alighting()).isEqualTo(BoardingRule.FORBIDDEN);
        assertThat(trips.getLast().visits()).isSameAs(first.visits());
        assertThat(trips.getLast().days()).isSameAs(first.days()).containsExactly(DAY);
    }

    @Test
    void everyBrokenTripIsCountedAndAPatternWithoutTripsDisappears() {
        var twoCalls = pattern(stop(1, "A"), stop(2, "B"))
                .addTrips(trip("good", List.of(100, 200), List.of()))
                .addTrips(trip("too-few-arrivals", List.of(100), List.of()))
                .addTrips(trip("too-many-arrivals", List.of(100, 200, 300), List.of()))
                .addTrips(trip("departures-of-another-length", List.of(100, 200), List.of(100)))
                .addTrips(trip("leaves-before-arriving", List.of(100, 200), List.of(90, 200)))
                .addTrips(trip("goes-back-in-time", List.of(200, 100), List.of()));
        var oneCall = pattern(stop(1, "A")).addTrips(trip("one-call", List.of(100), List.of()));
        var unknownStop = pattern(stop(1, "A"), stop(2, "Z"))
                .addTrips(trip("unknown-stop", List.of(100, 200), List.of()));
        var sequence = pattern(stop(2, "A"), stop(2, "B"))
                .addTrips(trip("sequence-not-increasing", List.of(100, 200), List.of()))
                .addTrips(trip("sequence-not-increasing-either", List.of(100, 200), List.of()));

        LineTrips lineTrips = map(twoCalls.build(), oneCall.build(), unknownStop.build(), sequence.build());

        assertThat(lineTrips.trips()).extracting(trip -> trip.id().value()).containsExactly("good");
        assertThat(lineTrips.skippedTrips()).isEqualTo(9);
    }

    private LineTrips map(LinePattern... patterns) {
        var response = GetLinePatternsResponse.newBuilder().setHash(VERSION.hash()).setRouteId(LINE.routeId())
                .addAllPatterns(List.of(patterns)).build();
        return mapper.map(response, catalog, LINE, services);
    }

    private static Map<String, Stop> stops(String... ids) {
        Map<String, Stop> stops = new LinkedHashMap<>();
        for (String id : ids) {
            stops.put(id, new Stop(VERSION, id, Optional.of(id), "Stop " + id, Optional.empty(), Optional.empty()));
        }
        return stops;
    }

    private static LinePattern.Builder pattern(PatternStop... stops) {
        return LinePattern.newBuilder().addAllStops(List.of(stops));
    }

    private static PatternStop stop(int sequence, String stopId) {
        return PatternStop.newBuilder().setStopSequence(sequence).setStopId(stopId).setPickupType(0)
                .setDropOffType(0).build();
    }

    private static PatternTrip trip(String tripId, List<Integer> arrivals, List<Integer> departures) {
        return PatternTrip.newBuilder().setTripId(tripId).setServiceId("weekday").addAllArrivalSeconds(arrivals)
                .addAllDepartureSeconds(departures).build();
    }
}
