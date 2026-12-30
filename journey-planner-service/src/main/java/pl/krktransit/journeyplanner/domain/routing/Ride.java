package pl.krktransit.journeyplanner.domain.routing;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.StopVisit;
import pl.krktransit.journeyplanner.domain.timetable.Trip;

public record Ride(Trip trip, ServiceDay day, int boarding, int alighting) {
    public Ride {
        Objects.requireNonNull(trip, "trip");
        Objects.requireNonNull(day, "day");
        if (boarding < 0 || alighting <= boarding || alighting >= trip.visits().size()) {
            throw new IllegalArgumentException("ride must alight after boarding within the trip");
        }
        if (!trip.runsOn(day.date())) {
            throw new IllegalArgumentException("trip does not run on the day of the ride");
        }
    }

    public Instant departure() {
        return day.at(trip.times().departure(boarding));
    }

    public Instant arrival() {
        return day.at(trip.times().arrival(alighting));
    }

    public StopVisit boardingVisit() {
        return trip.visits().get(boarding);
    }

    public StopVisit alightingVisit() {
        return trip.visits().get(alighting);
    }

    public List<StopVisit> visits() {
        return trip.visits().subList(boarding, alighting + 1);
    }
}
