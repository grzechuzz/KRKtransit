package pl.krktransit.journeyplanner.adapter.outbound.raptor;

import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.naviqore.raptor.router.RaptorConfig;
import org.naviqore.raptor.router.RaptorRouter;
import org.naviqore.raptor.router.RaptorRouterBuilder;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.StopVisit;
import pl.krktransit.journeyplanner.domain.timetable.Trip;

final class RouterAssembly {
    private static final Comparator<List<String>> PATTERN_ORDER =
            Comparator.comparing(pattern -> pattern.toArray(String[]::new), Arrays::compare);

    private final NumberedTimetable timetable;
    private final RaptorRouterBuilder builder;

    private RouterAssembly(NumberedTimetable timetable, ServiceDayMasks masks, Duration minimumTransfer) {
        this.timetable = timetable;
        this.builder = RaptorRouter.builder(RaptorConfig.builder().maskProvider(masks)
                .sameStopTransferDurationDefault(Math.toIntExact(minimumTransfer.toSeconds()))
                .stopTimeCacheSize(ServiceDayMasks.LIMIT).build());
    }

    static RaptorRouter assemble(NumberedTimetable timetable, ServiceDayMasks masks, Duration minimumTransfer) {
        return new RouterAssembly(timetable, masks, minimumTransfer).router();
    }

    private RaptorRouter router() {
        timetable.standIds().forEach(builder::addStop);
        addTrips();
        if (!timetable.days().isEmpty()) {
            builder.setServiceDays(timetable.days().first(), timetable.days().last());
        }
        RaptorRouter router = builder.build();
        timetable.days().forEach(router::prepareStopTimesForDate);
        return router;
    }

    private void addTrips() {
        List<List<String>> patterns = timetable.trips().stream().map(this::pattern).toList();
        Map<List<String>, String> routes = addRoutes(patterns);
        for (int position = 0; position < patterns.size(); position++) {
            List<String> pattern = patterns.get(position);
            addTrip(NumberedId.of(position), routes.get(pattern), pattern, timetable.trips().get(position));
        }
    }

    private Map<List<String>, String> addRoutes(List<List<String>> patterns) {
        Map<List<String>, String> routes = new HashMap<>();
        for (List<String> pattern : patterns.stream().distinct().sorted(PATTERN_ORDER).toList()) {
            String route = NumberedId.of(routes.size());
            routes.put(pattern, route);
            builder.addRoute(route, ServiceDay.ZONE, pattern);
        }
        return routes;
    }

    private void addTrip(String tripId, String route, List<String> pattern, Trip trip) {
        builder.addTrip(tripId, route);
        for (int call = 0; call < pattern.size(); call++) {
            StopVisit visit = trip.visits().get(call);
            builder.addStopTime(route, tripId, call, pattern.get(call), trip.times().arrival(call),
                    trip.times().departure(call), visit.boarding().allowed(), visit.alighting().allowed());
        }
    }

    private List<String> pattern(Trip trip) {
        return trip.visits().stream().map(visit -> timetable.standId(visit.stop())).toList();
    }
}
