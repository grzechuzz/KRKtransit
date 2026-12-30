package pl.krktransit.journeyplanner.application.timetable;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import pl.krktransit.journeyplanner.application.port.JourneyRouter;
import pl.krktransit.journeyplanner.application.port.RoutingView;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.Stop;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.domain.timetable.Trip;

public record SnapshotBuilder(JourneyRouter router, TransferPolicy transfers, Clock clock) {
    TimetableSnapshot build(List<FeedId> feeds, Map<FeedId, FeedTimetable> carriers) {
        Timetable timetable = joined(carriers);
        Optional<RoutingView> routing = carriers.isEmpty()
                ? Optional.empty() : Optional.of(router.build(timetable, transfers.minimum()));
        return new TimetableSnapshot(feeds, carriers, timetable, routing, StopAccess.of(timetable), clock.instant());
    }

    private static Timetable joined(Map<FeedId, FeedTimetable> carriers) {
        List<Stop> stops = carriers.values().stream().flatMap(carrier -> carrier.stops().stream()).toList();
        List<Trip> trips = carriers.values().stream().flatMap(carrier -> carrier.trips().stream()).toList();
        return new Timetable(stops, trips);
    }
}
