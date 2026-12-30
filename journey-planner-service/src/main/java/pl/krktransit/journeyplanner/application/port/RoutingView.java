package pl.krktransit.journeyplanner.application.port;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;

public interface RoutingView {
    List<Journey> search(SearchMode mode, Set<StopKey> origins, Set<StopKey> destinations, Instant moment,
                         Duration slice, int maximumTransfers, Duration maximumJourney);

    RoutingUsage usage();
}
