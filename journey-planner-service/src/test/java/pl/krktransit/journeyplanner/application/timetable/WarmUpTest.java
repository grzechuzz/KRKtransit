package pl.krktransit.journeyplanner.application.timetable;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.BUS;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.TODAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.adapter.outbound.raptor.RaptorJourneyRouter;
import pl.krktransit.journeyplanner.application.port.JourneyRouter;
import pl.krktransit.journeyplanner.application.port.RoutingUsage;
import pl.krktransit.journeyplanner.application.port.RoutingView;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.RoutingPolicy;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.MutableNanoTime;
import pl.krktransit.journeyplanner.support.RecordedLog;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class WarmUpTest {
    private static final VersionId CURRENT = version(BUS, "current");

    private final MutableNanoTime nanoTime = new MutableNanoTime();
    private final List<Instant> searched = new ArrayList<>();
    private final List<Boolean> publishedWhenSearched = new ArrayList<>();
    private Runnable duringSearch = () -> { };
    private final RefreshedTimetable planner = new RefreshedTimetable(observedRouter(),
            new WarmUp(RoutingPolicy.STANDARD, nanoTime)::run);

    @AfterEach
    void stop() {
        Thread.interrupted();
        planner.close();
    }

    @Test
    void searchesEveryLoadedDayBeforeTheSnapshotIsPublished() {
        planner.publish(CURRENT, -1, 13, "111", "222");

        planner.refreshed();

        assertThat(searched).hasSize(WarmUp.ATTEMPTS * RoutingPolicy.STANDARD.slices());
        assertThat(searched.stream().map(moment -> ServiceDay.onLocalDateOf(moment).date()).distinct())
                .containsExactlyInAnyOrder(TODAY.minusDays(1).datesUntil(TODAY.plusDays(14)).toArray(LocalDate[]::new));
        assertThat(publishedWhenSearched).containsOnly(false);
    }

    @Test
    void attemptsBetweenTheSameStopsAreNotCountedAsSearches() {
        planner.schedule.publish(CURRENT, new SyntheticTimetable().in(CURRENT).on(TODAY)
                .trip("loop", "111", call("A", "8:00"), call("B", "8:10"), call("A", "8:20"))
                .trip("line", "222", call("A", "9:00"), call("B", "9:10")).build());

        try (var log = new RecordedLog()) {
            planner.refreshed();

            int searches = searched.size() / RoutingPolicy.STANDARD.slices();
            assertThat(searches).isEqualTo(WarmUp.ATTEMPTS / 2);
            assertThat(log.text()).contains("attempts=" + WarmUp.ATTEMPTS + " searches=" + searches + " ");
        }
    }

    @Test
    void stopsAtTheTimeLimitAndPublishes() {
        planner.publish(CURRENT, -1, 13, "111");
        duringSearch = () -> nanoTime.advance(WarmUp.LIMIT.dividedBy(4));

        planner.refreshed();

        assertThat(searched).hasSize(4);
        assertThat(planner.drainedFailures()).containsExactly(0, 0, 0);
    }

    @Test
    void stopsWhenTheServiceIsClosing() {
        planner.publish(CURRENT, -1, 13, "111");
        duringSearch = () -> Thread.currentThread().interrupt();

        planner.refresh.runCycle();

        assertThat(searched).hasSize(1);
    }

    @Test
    void failedWarmUpIsLoggedAndDoesNotHoldTheTimetableBack() {
        planner.publish(CURRENT, -1, 13, "111");
        duringSearch = () -> {
            throw new IllegalStateException("characteristic message");
        };

        try (var log = new RecordedLog()) {
            assertThat(planner.refreshed().carriers()).containsOnlyKeys(BUS);
            assertThat(log.text()).contains("stage=WARMING").doesNotContain("characteristic message");
        }
        assertThat(planner.drainedFailures()).containsExactly(0, 0, 0);
    }

    private JourneyRouter observedRouter() {
        return this::observed;
    }

    private RoutingView observed(Timetable timetable, Duration minimumTransfer) {
        RoutingView view = new RaptorJourneyRouter().build(timetable, minimumTransfer);
        return new RoutingView() {
            @Override
            public List<Journey> search(SearchMode mode, Set<StopKey> origins, Set<StopKey> destinations,
                                        Instant moment, Duration slice, int transfers, Duration longest) {
                searched.add(moment);
                publishedWhenSearched.add(planner.current.snapshot().isPresent());
                duringSearch.run();
                return view.search(mode, origins, destinations, moment, slice, transfers, longest);
            }

            @Override
            public RoutingUsage usage() {
                return view.usage();
            }
        };
    }
}
