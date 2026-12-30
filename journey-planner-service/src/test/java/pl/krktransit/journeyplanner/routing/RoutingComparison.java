package pl.krktransit.journeyplanner.routing;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import pl.krktransit.journeyplanner.application.port.RoutingView;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.Ride;
import pl.krktransit.journeyplanner.domain.routing.RoutingPolicy;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;

public final class RoutingComparison {
    private static final RoutingPolicy LIMITS = RoutingPolicy.STANDARD;

    private final Timetable timetable;
    private final ConnectionScan scan;
    private final RoutingView view;

    public record Query(SearchMode mode, Set<StopKey> origins, Set<StopKey> destinations, Instant moment) {
    }

    public record Result(Query query, Set<ConnectionScan.Option> expected, List<Journey> found,
                         Set<ConnectionScan.Option> omittedAtTheEdge, List<String> differences) {
        public boolean emptiedByTheEdge() {
            return found.isEmpty() && !omittedAtTheEdge.isEmpty();
        }
    }

    public RoutingComparison(Timetable timetable, RoutingView view) {
        this.timetable = timetable;
        this.view = view;
        this.scan = new ConnectionScan(ConnectionNetwork.of(timetable), TransferPolicy.STANDARD.minimum());
    }

    public Result compare(Query query) {
        ConnectionScan.Answer answer = scan.search(query.mode(), query.origins(), query.destinations(), query.moment(),
                LIMITS.searchRange(), LIMITS.maximumTransfers(), LIMITS.maximumJourney());
        List<Journey> found = view.search(query.mode(), query.origins(), query.destinations(), query.moment(),
                LIMITS.searchRange(), LIMITS.maximumTransfers(), LIMITS.maximumJourney());
        Set<ConnectionScan.Option> reported = found.stream().map(RoutingComparison::option).collect(Collectors.toSet());
        Set<ConnectionScan.Option> missing = without(answer.journeys(), reported);
        Set<ConnectionScan.Option> omitted = new HashSet<>(missing);
        omitted.retainAll(answer.beatenFromOutside());
        return new Result(query, answer.journeys(), found, omitted, differences(query, answer, found, reported));
    }

    static ConnectionScan.Option option(Journey journey) {
        return new ConnectionScan.Option(journey.departure(), journey.arrival(), journey.rides().size());
    }

    private List<String> differences(Query query, ConnectionScan.Answer answer, List<Journey> found,
                                     Set<ConnectionScan.Option> reported) {
        List<String> differences = new ArrayList<>();
        without(without(answer.journeys(), reported), answer.beatenFromOutside())
                .forEach(option -> differences.add("missing " + option));
        without(reported, answer.journeys()).forEach(option -> differences.add("unexpected " + option));
        found.stream().filter(journey -> !isPossible(query, journey))
                .forEach(journey -> differences.add("impossible " + journey));
        if (found.size() != reported.size()) {
            differences.add("repeated journeys " + found);
        }
        return differences;
    }

    private boolean isPossible(Query query, Journey journey) {
        return query.origins().contains(timetable.keyOf(journey.rides().getFirst().boardingVisit().stop()))
                && query.destinations().contains(timetable.keyOf(journey.rides().getLast().alightingVisit().stop()))
                && journey.rides().stream().allMatch(RoutingComparison::isAllowed) && changesArePossible(journey);
    }

    private boolean changesArePossible(Journey journey) {
        for (int next = 1; next < journey.rides().size(); next++) {
            Ride from = journey.rides().get(next - 1);
            Ride to = journey.rides().get(next);
            if (!timetable.keyOf(from.alightingVisit().stop()).equals(timetable.keyOf(to.boardingVisit().stop()))
                    || !TransferPolicy.STANDARD.allows(TransferPolicy.STANDARD.slack(from.arrival(), to.departure()))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAllowed(Ride ride) {
        return ride.boardingVisit().boarding().allowed() && ride.alightingVisit().alighting().allowed();
    }

    private static Set<ConnectionScan.Option> without(Set<ConnectionScan.Option> all,
                                                      Set<ConnectionScan.Option> removed) {
        return all.stream().filter(option -> !removed.contains(option)).collect(Collectors.toSet());
    }
}
