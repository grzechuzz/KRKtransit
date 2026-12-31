package pl.krktransit.journeyplanner.routing;

import java.util.Arrays;

final class ScanPass {
    static final long NEVER = Long.MAX_VALUE;
    private static final int NOT_ABOARD = 0;

    private final ScanTask task;
    private final Connections connections;
    private final long first;
    private final long end;
    private final long latestFinish;
    private final long[][] readyAfterRides;
    private final long[] finishes;
    private final int[] ridesAboard;

    ScanPass(ScanTask task, long first, long end) {
        this.task = task;
        this.connections = task.connections();
        this.first = first;
        this.end = end;
        latestFinish = first + task.longestJourney();
        readyAfterRides = new long[task.mostRides() + 1][task.starts().length];
        Arrays.stream(readyAfterRides).forEach(ready -> Arrays.fill(ready, NEVER));
        finishes = new long[task.mostRides() + 1];
        Arrays.fill(finishes, NEVER);
        ridesAboard = new int[task.vehicles()];
    }

    long[] finishes() {
        for (int connection = connections.firstDepartingFrom(first); isWithinReach(connection); connection++) {
            board(connection);
            if (ridesAboard[connections.vehicle[connection]] != NOT_ABOARD) {
                alight(connection);
            }
        }
        return finishes;
    }

    private boolean isWithinReach(int connection) {
        return connection < connections.size() && connections.departure[connection] <= latestFinish;
    }

    private void board(int connection) {
        if (!connections.boards[connection]) {
            return;
        }
        int vehicle = connections.vehicle[connection];
        int worthwhile = ridesAboard[vehicle] == NOT_ABOARD ? task.mostRides() : ridesAboard[vehicle] - 1;
        for (int rides = 1; rides <= worthwhile; rides++) {
            if (canBoardAs(rides, connection)) {
                ridesAboard[vehicle] = rides;
                return;
            }
        }
    }

    private boolean canBoardAs(int rides, int connection) {
        int stand = connections.from[connection];
        int departure = connections.departure[connection];
        return rides == 1 ? task.starts()[stand] && departure < end : readyAfterRides[rides - 1][stand] <= departure;
    }

    private void alight(int connection) {
        int arrival = connections.arrival[connection];
        if (!connections.alights[connection] || arrival > latestFinish) {
            return;
        }
        int stand = connections.to[connection];
        for (int rides = ridesAboard[connections.vehicle[connection]]; rides <= task.mostRides(); rides++) {
            long ready = arrival + task.minimumTransfer();
            readyAfterRides[rides][stand] = Math.min(readyAfterRides[rides][stand], ready);
            if (task.ends()[stand]) {
                finishes[rides] = Math.min(finishes[rides], arrival);
            }
        }
    }
}
