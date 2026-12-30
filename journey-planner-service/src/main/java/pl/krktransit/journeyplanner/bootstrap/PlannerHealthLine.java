package pl.krktransit.journeyplanner.bootstrap;

import java.util.Optional;
import pl.krktransit.journeyplanner.application.port.RoutingUsage;
import pl.krktransit.journeyplanner.application.search.SearchLoad;
import pl.krktransit.journeyplanner.application.search.SearchTotals;
import pl.krktransit.journeyplanner.application.timetable.TimetableLimits;
import pl.krktransit.journeyplanner.application.timetable.TimetableSize;

final class PlannerHealthLine {
    private static final String NONE = "none";

    private PlannerHealthLine() {
    }

    static String format(boolean serving, SearchLoad load, Optional<RoutingUsage> masks, TimetableSize size,
                         TimetableLimits limits) {
        return "event=planner_health serving=" + serving + outcomes(load.totals()) + occupancy(load)
                + computeTimes(load.totals()) + memory(masks, size, limits);
    }

    private static String outcomes(SearchTotals totals) {
        return " searches_1m=" + totals.searches() + " no_route_1m=" + totals.withoutRoute()
                + " failed_1m=" + totals.failed() + " timeout_1m=" + totals.timedOut()
                + " rejected_1m=" + totals.refusedAsBusy();
    }

    private static String occupancy(SearchLoad load) {
        return " in_flight=" + load.inFlight() + " in_flight_limit=" + load.inFlightLimit()
                + " queued=" + load.queued() + " queue_limit=" + load.queueLimit();
    }

    private static String computeTimes(SearchTotals totals) {
        SearchTotals.ComputeTimes times = totals.computeTimes();
        return " compute_le_100ms_1m=" + times.within100Millis() + " compute_le_300ms_1m=" + times.within300Millis()
                + " compute_le_1s_1m=" + times.withinSecond() + " compute_gt_1s_1m=" + times.overSecond()
                + " schedule_legs_1m=" + totals.scheduleLegs();
    }

    private static String memory(Optional<RoutingUsage> masks, TimetableSize size, TimetableLimits limits) {
        return " mask_days=" + masks.map(usage -> Integer.toString(usage.days())).orElse(NONE)
                + " mask_limit=" + masks.map(usage -> Integer.toString(usage.limit())).orElse(NONE)
                + " trips_total=" + size.trips() + " trips_limit=" + limits.trips()
                + " stop_times_total=" + size.stopTimes() + " stop_times_limit=" + limits.stopTimes();
    }
}
