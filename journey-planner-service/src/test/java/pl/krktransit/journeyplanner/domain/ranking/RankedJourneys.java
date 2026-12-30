package pl.krktransit.journeyplanner.domain.ranking;

import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;

import java.util.List;
import java.util.stream.Stream;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.Ride;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

final class RankedJourneys {
    private RankedJourneys() {
    }

    record Place(String stopId, String code) {
        static Place coded(String code) {
            return new Place("id-" + code, code);
        }

        static Place uncoded(String stopId) {
            return new Place(stopId, "");
        }
    }

    static Ride ride(VersionId version, String line, String tripId, Place from, String departure, Place to,
                     String arrival) {
        var timetable = new SyntheticTimetable().in(version)
                .stop(from.stopId(), from.code())
                .stop(to.stopId(), to.code())
                .trip(tripId, line, call(from.stopId(), departure), call(to.stopId(), arrival))
                .build();
        var trip = SyntheticTimetable.find(timetable, tripId);
        return SyntheticTimetable.ride(trip, SyntheticTimetable.DAY, from.stopId(), to.stopId());
    }

    static Ride ride(String line, String tripId, Place from, String departure, Place to, String arrival) {
        var version = SyntheticTimetable.version(SyntheticTimetable.BUS, "current");
        return ride(version, line, tripId, from, departure, to, arrival);
    }

    static Journey journey(Ride... rides) {
        return new Journey(List.of(rides));
    }

    static Journey direct(String tripId, String departure, String arrival) {
        return direct("1", tripId, departure, arrival);
    }

    static Journey direct(String line, String tripId, String departure, String arrival) {
        return journey(ride(line, tripId, Place.coded("100-01"), departure, Place.coded("200-01"), arrival));
    }

    static Journey changing(String tripId, String departure, String change, String onward, String arrival) {
        var middle = Place.coded("150-01");
        return journey(
                ride("2", tripId + "-first", Place.coded("100-01"), departure, middle, change),
                ride("3", tripId + "-second", middle, onward, Place.coded("200-01"), arrival));
    }

    static List<String> names(Stream<Journey> journeys) {
        return journeys.map(found -> found.rides().getFirst().trip().id().value().replace("-first", "")).toList();
    }
}
