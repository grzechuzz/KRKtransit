package pl.krktransit.journeyplanner.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import io.grpc.Status;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.application.search.SearchLoad;
import pl.krktransit.journeyplanner.application.search.SearchTotals;
import pl.krktransit.journeyplanner.application.timetable.Readiness;
import pl.krktransit.journeyplanner.application.timetable.TimetableLimits;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class HealthReportTest {
    private static final SearchLoad BUSY = new SearchLoad(2, 2, 3, 4,
            new SearchTotals(10, 1, 2, 5, 6, new SearchTotals.ComputeTimes(3, 7, 9, 1), 41));
    private static final SearchLoad IDLE = new SearchLoad(0, 2, 0, 4,
            new SearchTotals(0, 0, 0, 0, 0, new SearchTotals.ComputeTimes(0, 0, 0, 0), 0));

    private final PlannerFixture planner = new PlannerFixture();

    @AfterEach
    void stop() {
        planner.close();
    }

    @Test
    void reportsThePlannerAndEveryConfiguredFeed() {
        planner.publish(version(SyntheticTimetable.BUS, "current"), -1, 13);
        planner.publish(version(SyntheticTimetable.MOBILIS, "current"), -1, 12);
        planner.refresh.runCycle();
        var next = version(SyntheticTimetable.BUS, "next");
        planner.publish(next, -1, 13);
        planner.schedule.fail(request -> request.hash().equals(next.hash()), Status.UNAVAILABLE, null);
        planner.clock.advance(Duration.ofSeconds(85));
        planner.refresh.runCycle();
        planner.clock.advance(Duration.ofSeconds(5));
        var ready = new Readiness(planner.current, planner.clock).assess();

        assertThat(report(() -> BUSY, ready).lines()).containsExactly(
                "event=planner_health serving=true searches_1m=10 no_route_1m=1 failed_1m=2 timeout_1m=5"
                        + " rejected_1m=6 in_flight=2 in_flight_limit=2 queued=3 queue_limit=4"
                        + " compute_le_100ms_1m=3 compute_le_300ms_1m=7 compute_le_1s_1m=9 compute_gt_1s_1m=1"
                        + " schedule_legs_1m=41 mask_days=15 mask_limit=17 trips_total=29 trips_limit=200000"
                        + " stop_times_total=58 stop_times_limit=4000000",
                "event=planner_data_health feed=krakow:mpk-bus ready=true schedule_age_s=90 list_age_s=5"
                        + " last_service_date=2027-01-25 trips=15 stop_times=30 skipped_trips=0"
                        + " refresh_failures_1m=1",
                "event=planner_data_health feed=krakow:mobilis-bus ready=true schedule_age_s=0 list_age_s=5"
                        + " last_service_date=2027-01-24 trips=14 stop_times=28 skipped_trips=0"
                        + " refresh_failures_1m=0",
                "event=planner_data_health feed=krakow:mpk-tram ready=false schedule_age_s=none list_age_s=5"
                        + " last_service_date=none trips=0 stop_times=0 skipped_trips=0 refresh_failures_1m=0");
    }

    @Test
    void missingValuesBeforeTheFirstListingAreNone() {
        assertThat(report(() -> IDLE, Readiness.Assessment.NOTHING).lines()).startsWith(
                "event=planner_health serving=false searches_1m=0 no_route_1m=0 failed_1m=0 timeout_1m=0"
                        + " rejected_1m=0 in_flight=0 in_flight_limit=2 queued=0 queue_limit=4"
                        + " compute_le_100ms_1m=0 compute_le_300ms_1m=0 compute_le_1s_1m=0 compute_gt_1s_1m=0"
                        + " schedule_legs_1m=0 mask_days=none mask_limit=none trips_total=0 trips_limit=200000"
                        + " stop_times_total=0 stop_times_limit=4000000",
                "event=planner_data_health feed=krakow:mpk-bus ready=false schedule_age_s=none list_age_s=none"
                        + " last_service_date=none trips=0 stop_times=0 skipped_trips=0 refresh_failures_1m=0")
                .hasSize(4);
    }

    @Test
    void lineThatCannotBeBuiltDoesNotStopTheOthers() {
        Supplier<SearchLoad> broken = () -> {
            throw new IllegalStateException("counters refused");
        };

        assertThat(report(broken, new Readiness.Assessment(Set.of())).lines())
                .extracting(line -> line.substring(0, line.indexOf(' ')))
                .isEqualTo(List.of("event=planner_data_health", "event=planner_data_health",
                        "event=planner_data_health"));
    }

    private HealthReport report(Supplier<SearchLoad> load, Readiness.Assessment readiness) {
        return new HealthReport(PlannerFixture.FEEDS, planner.current, planner.history, load, () -> readiness,
                TimetableLimits.STANDARD, planner.clock);
    }
}
