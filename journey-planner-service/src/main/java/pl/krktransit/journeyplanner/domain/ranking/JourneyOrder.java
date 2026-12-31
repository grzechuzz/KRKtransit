package pl.krktransit.journeyplanner.domain.ranking;

import java.util.Comparator;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.Ride;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.timetable.Stop;

public final class JourneyOrder {
    private static final Comparator<Journey> EARLIER_ARRIVAL = Comparator.comparing(Journey::arrival);
    private static final Comparator<Journey> LATER_DEPARTURE =
            Comparator.comparing(Journey::departure, Comparator.reverseOrder());
    private static final Comparator<Journey> FEWER_TRANSFERS = Comparator.comparingInt(Journey::transfers);
    private static final Comparator<Ride> RIDE_KEY = Comparator
            .<Ride, String>comparing(ride -> ride.trip().feed().name())
            .thenComparing(ride -> stand(ride.boardingVisit().stop()))
            .thenComparing(ride -> stand(ride.alightingVisit().stop()))
            .thenComparing(ride -> ride.trip().version().hash())
            .thenComparing(ride -> ride.day().date())
            .thenComparing(ride -> ride.trip().id().value())
            .thenComparingInt(ride -> ride.boardingVisit().stopSequence())
            .thenComparingInt(ride -> ride.alightingVisit().stopSequence());

    private JourneyOrder() {
    }

    public static Comparator<Journey> of(Preference preference, SearchMode mode) {
        return byPreference(preference, mode).thenComparing(JourneyOrder::compareRideByRide);
    }

    private static Comparator<Journey> byPreference(Preference preference, SearchMode mode) {
        return switch (preference) {
            case FASTEST, LESS_WALKING -> fastest(mode);
            case FEWER_TRANSFERS -> FEWER_TRANSFERS.thenComparing(fastest(mode));
        };
    }

    private static Comparator<Journey> fastest(SearchMode mode) {
        return switch (mode) {
            case DEPART_AT -> EARLIER_ARRIVAL.thenComparing(FEWER_TRANSFERS).thenComparing(LATER_DEPARTURE);
            case ARRIVE_BY -> LATER_DEPARTURE.thenComparing(FEWER_TRANSFERS).thenComparing(EARLIER_ARRIVAL);
        };
    }

    private static int compareRideByRide(Journey first, Journey second) {
        int shared = Math.min(first.rides().size(), second.rides().size());
        for (int index = 0; index < shared; index++) {
            int order = RIDE_KEY.compare(first.rides().get(index), second.rides().get(index));
            if (order != 0) {
                return order;
            }
        }
        return Integer.compare(first.rides().size(), second.rides().size());
    }

    private static String stand(Stop stop) {
        return stop.code().orElse(stop.stopId());
    }
}
