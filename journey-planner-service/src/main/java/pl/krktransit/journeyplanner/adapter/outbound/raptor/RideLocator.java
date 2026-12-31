package pl.krktransit.journeyplanner.adapter.outbound.raptor;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.naviqore.raptor.Leg;
import pl.krktransit.journeyplanner.domain.routing.Ride;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.StopVisit;
import pl.krktransit.journeyplanner.domain.timetable.Trip;

final class RideLocator {
    private final NumberedTimetable timetable;

    RideLocator(NumberedTimetable timetable) {
        this.timetable = timetable;
    }

    Ride locate(Leg leg) {
        Trip trip = timetable.trip(leg.getTripId());
        return trip.days().stream().sorted().map(ServiceDay::new).map(day -> rideOn(day, trip, leg))
                .flatMap(Optional::stream).findFirst()
                .orElseThrow(() -> new IllegalStateException("routing result matches no calls of its trip"));
    }

    private Optional<Ride> rideOn(ServiceDay day, Trip trip, Leg leg) {
        long departure = secondsInto(day, leg.getDepartureTime());
        long arrival = secondsInto(day, leg.getArrivalTime());
        for (int boarding = 0; boarding < trip.visits().size(); boarding++) {
            if (!boardsAt(trip, boarding, leg, departure)) {
                continue;
            }
            for (int alighting = boarding + 1; alighting < trip.visits().size(); alighting++) {
                if (alightsAt(trip, alighting, leg, arrival)) {
                    return Optional.of(new Ride(trip, day, boarding, alighting));
                }
            }
        }
        return Optional.empty();
    }

    private boolean boardsAt(Trip trip, int call, Leg leg, long departure) {
        StopVisit visit = trip.visits().get(call);
        return trip.times().departure(call) == departure && visit.boarding().allowed()
                && timetable.standId(visit.stop()).equals(leg.getFromStopId());
    }

    private boolean alightsAt(Trip trip, int call, Leg leg, long arrival) {
        StopVisit visit = trip.visits().get(call);
        return trip.times().arrival(call) == arrival && visit.alighting().allowed()
                && timetable.standId(visit.stop()).equals(leg.getToStopId());
    }

    private static long secondsInto(ServiceDay day, OffsetDateTime moment) {
        return Duration.between(day.start(), moment.toInstant()).toSeconds();
    }
}
