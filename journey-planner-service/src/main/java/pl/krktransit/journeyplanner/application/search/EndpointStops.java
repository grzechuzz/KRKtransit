package pl.krktransit.journeyplanner.application.search;

import java.util.Collections;
import java.util.Optional;
import java.util.Set;
import pl.krktransit.journeyplanner.application.timetable.StopAccess;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;

record EndpointStops(Set<StopKey> origins, Set<StopKey> destinations) {
    static Optional<EndpointStops> of(Timetable timetable, SearchRequest request) {
        return stands(timetable, request.origin()).flatMap(origins ->
                stands(timetable, request.destination()).map(destinations -> new EndpointStops(origins, destinations)));
    }

    boolean areKnown() {
        return !origins.isEmpty() && !destinations.isEmpty();
    }

    boolean overlap() {
        return !Collections.disjoint(origins, destinations);
    }

    boolean areServed(StopAccess access) {
        return origins.stream().anyMatch(access::boardingAllowed)
                && destinations.stream().anyMatch(access::alightingAllowed);
    }

    private static Optional<Set<StopKey>> stands(Timetable timetable, SearchEndpoint endpoint) {
        return switch (endpoint) {
            case SearchEndpoint.StopCode(String code) -> Optional.of(timetable.keysWithCode(code));
            case SearchEndpoint.StopGroup(String group) -> Optional.of(timetable.keysInGroup(group));
            case SearchEndpoint.Point ignored -> Optional.empty();
        };
    }
}
