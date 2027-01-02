package pl.krktransit.journeyplanner.application.timetable;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import pl.krktransit.journeyplanner.application.port.RoutingView;
import pl.krktransit.journeyplanner.domain.routing.RoutingPolicy;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.Stop;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.domain.timetable.Trip;

public final class WarmUp {
    static final int ATTEMPTS = 600;
    static final Duration LIMIT = Duration.ofSeconds(20);
    private static final System.Logger LOG = System.getLogger(WarmUp.class.getName());
    private static final int NOON_SECONDS = 12 * 3600;

    private final RoutingPolicy policy;
    private final LongSupplier nanoTime;

    public WarmUp(RoutingPolicy policy, LongSupplier nanoTime) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
    }

    public void run(TimetableSnapshot snapshot) {
        List<LocalDate> dates = List.copyOf(snapshot.timetable().days());
        if (snapshot.routing().isEmpty() || dates.isEmpty()) {
            return;
        }
        long started = nanoTime.getAsLong();
        int attempts = 0;
        int searches = 0;
        while (attempts < ATTEMPTS && mayContinue(started)) {
            LocalDate date = dates.get(attempts % dates.size());
            if (search(snapshot.routing().get(), snapshot.timetable(), date, attempts, started)) {
                searches++;
            }
            attempts++;
        }
        LOG.log(System.Logger.Level.INFO, "Warm-up finished: attempts=" + attempts + " searches=" + searches
                + " duration_ms=" + elapsed(started).toMillis());
    }

    private boolean search(RoutingView view, Timetable timetable, LocalDate date, int number, long started) {
        Set<StopKey> origins = standsAround(timetable, tripAt(timetable, number, 0).visits().getFirst().stop());
        Set<StopKey> destinations =
                standsAround(timetable, tripAt(timetable, number, ATTEMPTS / 2).visits().getLast().stop());
        if (!Collections.disjoint(origins, destinations)) {
            return false;
        }
        SearchMode mode = number % 2 == 0 ? SearchMode.DEPART_AT : SearchMode.ARRIVE_BY;
        Instant noon = new ServiceDay(date).at(NOON_SECONDS);
        for (int slice = 0; slice < policy.slices() && mayContinue(started); slice++) {
            view.search(mode, origins, destinations, noon.plus(policy.slice().multipliedBy(slice)),
                    policy.slice(), policy.maximumTransfers(), policy.maximumJourney());
        }
        return true;
    }

    private static Set<StopKey> standsAround(Timetable timetable, Stop stop) {
        return stop.group().map(timetable::keysInGroup).orElseGet(() -> Set.of(timetable.keyOf(stop)));
    }

    private static Trip tripAt(Timetable timetable, int number, int shift) {
        List<Trip> trips = timetable.trips();
        long position = (long) ((number + shift) % ATTEMPTS) * trips.size() / ATTEMPTS;
        return trips.get(Math.toIntExact(position));
    }

    private boolean mayContinue(long started) {
        return !Thread.currentThread().isInterrupted() && elapsed(started).compareTo(LIMIT) < 0;
    }

    private Duration elapsed(long started) {
        return Duration.ofNanos(nanoTime.getAsLong() - started);
    }
}
