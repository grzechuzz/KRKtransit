package pl.krktransit.journeyplanner.domain.ranking;

import java.util.List;
import java.util.Optional;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.Ride;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.Stop;

record CardKey(List<Leg> legs) {
    private record Place(Optional<String> group, Optional<String> stopId) {
        static Place of(Stop stop) {
            Optional<String> group = stop.group();
            return new Place(group, group.isPresent() ? Optional.empty() : Optional.of(stop.stopId()));
        }
    }

    private record Leg(FeedId feed, String line, Place boarding, Place alighting) {
        static Leg of(Ride ride) {
            return new Leg(ride.trip().feed(), ride.trip().line(), Place.of(ride.boardingVisit().stop()),
                    Place.of(ride.alightingVisit().stop()));
        }
    }

    static CardKey of(Journey journey) {
        return new CardKey(journey.rides().stream().map(Leg::of).toList());
    }
}
