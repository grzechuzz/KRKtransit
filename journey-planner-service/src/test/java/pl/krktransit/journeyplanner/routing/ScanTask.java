package pl.krktransit.journeyplanner.routing;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

record ScanTask(Connections connections, int vehicles, boolean[] starts, boolean[] ends, int mostRides,
                long minimumTransfer, long longestJourney) {
    record Found(long start, long finish, int rides) {
        boolean isAsGoodAs(Found other) {
            return start >= other.start && finish <= other.finish && rides <= other.rides;
        }
    }

    LongStream startsBetween(long first, long end) {
        return IntStream.range(connections.firstDepartingFrom(first), connections.firstDepartingFrom(end))
                .filter(connection -> connections.boards[connection] && starts[connections.from[connection]])
                .mapToLong(connection -> connections.departure[connection]).distinct();
    }

    List<Found> journeysStartingBetween(long first, long end) {
        long[] finishes = new ScanPass(this, first, end).finishes();
        List<Found> journeys = new ArrayList<>();
        long best = ScanPass.NEVER;
        for (int rides = 1; rides <= mostRides; rides++) {
            if (finishes[rides] < best) {
                best = finishes[rides];
                journeys.add(new Found(first, best, rides));
            }
        }
        return journeys;
    }
}
