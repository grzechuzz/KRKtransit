package pl.krktransit.journeyplanner.routing;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.domain.timetable.Trip;

public final class ConnectionNetwork {
    private final Map<StopKey, Integer> stands = new HashMap<>();
    private final Instant origin;
    private final int vehicles;
    private final Connections forward;
    private final Connections backward;

    private ConnectionNetwork(Timetable timetable, List<LocalDate> days) {
        timetable.stopKeys().forEach(key -> stands.put(key, stands.size()));
        origin = days.isEmpty() ? Instant.EPOCH : new ServiceDay(days.getFirst()).start();
        Loader loader = new Loader(timetable, days);
        vehicles = loader.vehicles;
        forward = loader.connections.orderedByDeparture();
        backward = loader.connections.runningBackInTime().orderedByDeparture();
    }

    public static ConnectionNetwork of(Timetable timetable) {
        return of(timetable, timetable.days());
    }

    public static ConnectionNetwork of(Timetable timetable, Set<LocalDate> days) {
        return new ConnectionNetwork(timetable, List.copyOf(new TreeSet<>(days)));
    }

    public int size() {
        return forward.size();
    }

    int vehicles() {
        return vehicles;
    }

    Connections forward() {
        return forward;
    }

    Connections backward() {
        return backward;
    }

    boolean[] marked(Set<StopKey> keys) {
        boolean[] marks = new boolean[stands.size()];
        for (StopKey key : keys) {
            Integer stand = stands.get(key);
            if (stand == null) {
                throw new IllegalArgumentException("stand is not part of this network");
            }
            marks[stand] = true;
        }
        return marks;
    }

    Duration sinceOrigin(Instant moment) {
        return Duration.between(origin, moment);
    }

    Instant at(long secondsFromOrigin) {
        return origin.plusSeconds(secondsFromOrigin);
    }

    private final class Loader {
        private final Timetable timetable;
        private final Connections connections;
        private int vehicles;
        private int filled;

        private Loader(Timetable timetable, List<LocalDate> days) {
            this.timetable = timetable;
            connections = new Connections(connectionsOn(days));
            for (Trip trip : timetable.trips()) {
                add(trip, days);
            }
        }

        private int connectionsOn(List<LocalDate> days) {
            return Math.toIntExact(timetable.trips().stream()
                    .mapToLong(trip -> (trip.visits().size() - 1) * days.stream().filter(trip::runsOn).count()).sum());
        }

        private void add(Trip trip, List<LocalDate> days) {
            int[] calls = trip.visits().stream().mapToInt(visit -> stands.get(timetable.keyOf(visit.stop()))).toArray();
            for (LocalDate day : days) {
                if (trip.runsOn(day)) {
                    addRun(trip, calls, Math.toIntExact(sinceOrigin(new ServiceDay(day).start()).toSeconds()));
                }
            }
        }

        private void addRun(Trip trip, int[] calls, int dayStart) {
            for (int call = 0; call + 1 < calls.length; call++) {
                connections.from[filled] = calls[call];
                connections.to[filled] = calls[call + 1];
                connections.vehicle[filled] = vehicles;
                connections.departure[filled] = dayStart + trip.times().departure(call);
                connections.arrival[filled] = dayStart + trip.times().arrival(call + 1);
                connections.boards[filled] = trip.visits().get(call).boarding().allowed();
                connections.alights[filled] = trip.visits().get(call + 1).alighting().allowed();
                filled++;
            }
            vehicles++;
        }
    }
}
