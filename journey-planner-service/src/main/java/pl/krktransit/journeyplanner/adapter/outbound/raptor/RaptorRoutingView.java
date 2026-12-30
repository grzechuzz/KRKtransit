package pl.krktransit.journeyplanner.adapter.outbound.raptor;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.naviqore.raptor.Connection;
import org.naviqore.raptor.QueryConfig;
import org.naviqore.raptor.TimeType;
import org.naviqore.raptor.router.RaptorRouter;
import pl.krktransit.journeyplanner.application.port.RoutingUsage;
import pl.krktransit.journeyplanner.application.port.RoutingView;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;

final class RaptorRoutingView implements RoutingView {
    private final NumberedTimetable timetable;
    private final ServiceDayMasks masks;
    private final RaptorRouter router;
    private final RideLocator rides;
    private final Duration minimumTransfer;

    RaptorRoutingView(NumberedTimetable timetable, ServiceDayMasks masks, RaptorRouter router,
                      Duration minimumTransfer) {
        this.timetable = timetable;
        this.masks = masks;
        this.router = router;
        this.rides = new RideLocator(timetable);
        this.minimumTransfer = minimumTransfer;
    }

    @Override
    public List<Journey> search(SearchMode mode, Set<StopKey> origins, Set<StopKey> destinations, Instant moment,
                                Duration slice, int maximumTransfers, Duration maximumJourney) {
        requireSeparateEnds(origins, destinations);
        QueryConfig limits = limits(maximumTransfers, maximumJourney);
        List<Connection> connections = switch (mode) {
            case DEPART_AT -> router.connectionRangeQuery(startingAt(origins, wholeSecondFrom(moment)),
                    endingAt(destinations), TimeType.DEPARTURE, slice, limits);
            case ARRIVE_BY -> router.connectionRangeQuery(
                    startingAt(destinations, moment.truncatedTo(ChronoUnit.SECONDS)),
                    endingAt(origins), TimeType.ARRIVAL, slice, limits);
        };
        return connections.stream().map(this::journey).toList();
    }

    @Override
    public RoutingUsage usage() {
        return masks.usage();
    }

    private QueryConfig limits(int maximumTransfers, Duration maximumJourney) {
        return QueryConfig.builder().minimumTransferDuration(Math.toIntExact(minimumTransfer.toSeconds()))
                .maximumTransfers(maximumTransfers).maximumTravelDuration(Math.toIntExact(maximumJourney.toSeconds()))
                .allowSourceTransfer(false).allowTargetTransfer(true).build();
    }

    private Map<String, OffsetDateTime> startingAt(Set<StopKey> stands, Instant moment) {
        OffsetDateTime local = moment.atZone(ServiceDay.ZONE).toOffsetDateTime();
        return stands.stream().collect(Collectors.toMap(timetable::standId, stand -> local));
    }

    private Map<String, Integer> endingAt(Set<StopKey> stands) {
        return stands.stream().collect(Collectors.toMap(timetable::standId, stand -> 0));
    }

    private Journey journey(Connection connection) {
        return new Journey(connection.getLegs().stream().map(rides::locate).toList());
    }

    private static Instant wholeSecondFrom(Instant moment) {
        Instant whole = moment.truncatedTo(ChronoUnit.SECONDS);
        return whole.equals(moment) ? whole : whole.plusSeconds(1);
    }

    private static void requireSeparateEnds(Set<StopKey> origins, Set<StopKey> destinations) {
        if (origins.isEmpty() || destinations.isEmpty() || !Collections.disjoint(origins, destinations)) {
            throw new IllegalArgumentException("origins and destinations must be separate and not empty");
        }
    }
}
