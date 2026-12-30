package pl.krktransit.journeyplanner.domain.timetable;

import java.util.Arrays;

public final class TripTimes {
    private static final int FEWEST_CALLS = 2;

    private final int[] arrivals;
    private final int[] departures;

    private TripTimes(int[] arrivals, int[] departures) {
        this.arrivals = arrivals;
        this.departures = departures;
    }

    public static TripTimes of(int[] arrivals, int[] departures) {
        if (!areOrdered(arrivals, departures)) {
            throw new IllegalArgumentException("trip times must cover two or more calls and never go back");
        }
        int[] kept = arrivals.clone();
        return new TripTimes(kept, Arrays.equals(arrivals, departures) ? kept : departures.clone());
    }

    public static boolean areOrdered(int[] arrivals, int[] departures) {
        if (arrivals.length < FEWEST_CALLS || arrivals.length != departures.length) {
            return false;
        }
        int previousDeparture = Integer.MIN_VALUE;
        for (int call = 0; call < arrivals.length; call++) {
            if (arrivals[call] < previousDeparture || departures[call] < arrivals[call]) {
                return false;
            }
            previousDeparture = departures[call];
        }
        return true;
    }

    public int calls() {
        return arrivals.length;
    }

    public int arrival(int call) {
        return arrivals[call];
    }

    public int departure(int call) {
        return departures[call];
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TripTimes times && Arrays.equals(arrivals, times.arrivals)
                && Arrays.equals(departures, times.departures);
    }

    @Override
    public int hashCode() {
        return 31 * Arrays.hashCode(arrivals) + Arrays.hashCode(departures);
    }
}
