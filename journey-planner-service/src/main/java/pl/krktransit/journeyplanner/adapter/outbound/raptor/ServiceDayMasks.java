package pl.krktransit.journeyplanner.adapter.outbound.raptor;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.naviqore.raptor.QueryConfig;
import org.naviqore.raptor.router.RaptorTripMaskProvider;
import pl.krktransit.journeyplanner.application.port.RoutingUsage;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.Trip;

final class ServiceDayMasks implements RaptorTripMaskProvider {
    static final int LIMIT = 17;

    private final NumberedTimetable timetable;
    private final Set<String> requestedKeys = ConcurrentHashMap.newKeySet();
    private Map<String, Trip[]> routeTrips = Map.of();

    ServiceDayMasks(NumberedTimetable timetable) {
        this.timetable = timetable;
    }

    @Override
    public void setTripIds(Map<String, String[]> routeTripIds) {
        Map<String, Trip[]> trips = new HashMap<>();
        routeTripIds.forEach((route, ids) ->
                trips.put(route, Arrays.stream(ids).map(timetable::trip).toArray(Trip[]::new)));
        routeTrips = Map.copyOf(trips);
    }

    @Override
    public String getServiceIdForDate(LocalDate date) {
        return timetable.days().contains(date) ? date.toString() : "empty" + noonOffset(date);
    }

    @Override
    public DayTripMask getDayTripMask(LocalDate date, QueryConfig query) {
        String key = getServiceIdForDate(date);
        requestedKeys.add(key);
        return new DayTripMask(key, date, timetable.days().contains(date) ? masksOn(date) : Map.of());
    }

    int requested() {
        return requestedKeys.size();
    }

    RoutingUsage usage() {
        return new RoutingUsage(Math.min(requested(), LIMIT), LIMIT);
    }

    private Map<String, RouteTripMask> masksOn(LocalDate date) {
        Map<String, RouteTripMask> masks = new HashMap<>();
        routeTrips.forEach((route, trips) -> masks.put(route, maskOn(date, trips)));
        return masks;
    }

    private static RouteTripMask maskOn(LocalDate date, Trip[] trips) {
        boolean[] running = new boolean[trips.length];
        for (int position = 0; position < trips.length; position++) {
            running[position] = trips[position].runsOn(date);
        }
        return new RouteTripMask(running);
    }

    private static String noonOffset(LocalDate date) {
        return ServiceDay.ZONE.getRules().getOffset(date.atTime(LocalTime.NOON)).getId();
    }
}
