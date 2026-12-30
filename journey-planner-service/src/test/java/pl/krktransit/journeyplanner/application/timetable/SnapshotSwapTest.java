package pl.krktransit.journeyplanner.application.timetable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.BUS;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.TODAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.seconds;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.adapter.outbound.raptor.RaptorJourneyRouter;
import pl.krktransit.journeyplanner.application.port.JourneyRouter;
import pl.krktransit.journeyplanner.application.port.RoutingUsage;
import pl.krktransit.journeyplanner.application.port.RoutingView;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

class SnapshotSwapTest {
    private static final VersionId CURRENT = version(BUS, "current");
    private static final VersionId NEXT = version(BUS, "next");

    private final StoppableRouter router = new StoppableRouter();
    private final RefreshedTimetable planner = new RefreshedTimetable(router);

    @AfterEach
    void stop() {
        router.searchMayFinish.countDown();
        planner.close();
    }

    @Test
    void runningSearchFinishesOnTheOldSnapshotAndTheNextOneUsesTheNew() throws Exception {
        planner.publish(CURRENT, -1, 13, "111");
        planner.refresh.runCycle();
        CompletableFuture<VersionId> running = CompletableFuture.supplyAsync(this::versionFoundBySearch);
        assertThat(router.searchStarted.await(10, TimeUnit.SECONDS)).isTrue();
        planner.publish(NEXT, -1, 13, "111");

        planner.refresh.runCycle();

        assertThat(running).isNotDone();
        assertThat(planner.snapshot().carriers().get(BUS).days().versions()).containsExactly(NEXT);
        router.searchMayFinish.countDown();
        assertThat(running.get(10, TimeUnit.SECONDS)).isEqualTo(CURRENT);
        assertThat(versionFoundBySearch()).isEqualTo(NEXT);
    }

    @Test
    void failedBuildLeavesThePreviousSnapshotAndCountsAsAFailedCycle() {
        planner.publish(CURRENT, -1, 13, "111");
        TimetableSnapshot working = planner.refreshed();
        planner.publish(NEXT, -1, 13, "111");
        router.buildFailure = new IllegalStateException("router refused");

        assertThat(planner.refreshed()).isSameAs(working);
        assertThat(planner.drainedFailures()).containsExactly(1, 1, 1);

        router.buildFailure = null;
        assertThat(planner.refreshed().carriers().get(BUS).days().versions()).containsExactly(NEXT);
        assertThat(planner.drainedFailures()).containsExactly(0, 0, 0);
    }

    @Test
    void errorDuringABuildIsNotSwallowed() {
        planner.publish(CURRENT, -1, 13, "111");
        router.buildError = new InternalError("broken virtual machine");

        assertThatThrownBy(planner.refresh::runCycle).isSameAs(router.buildError);
        assertThat(planner.current.snapshot()).isEmpty();
    }

    @Test
    void listenersSeeTheNewSnapshotAndTheirFailureDoesNotUndoIt() {
        List<TimetableSnapshot> seen = new ArrayList<>();
        planner.current.onReplacement(() -> seen.add(planner.snapshot()));
        planner.current.onReplacement(() -> {
            throw new IllegalStateException("listener refused");
        });
        planner.publish(CURRENT, -1, 13, "111");

        TimetableSnapshot first = planner.refreshed();
        planner.refresh.runCycle();
        planner.publish(NEXT, -1, 13, "111");
        TimetableSnapshot second = planner.refreshed();

        assertThat(seen).hasSize(2);
        assertThat(seen.getFirst()).isSameAs(first);
        assertThat(seen.getLast()).isSameAs(second).isNotSameAs(first);
        assertThat(planner.drainedFailures()).containsExactly(0, 0, 0);
    }

    private VersionId versionFoundBySearch() {
        TimetableSnapshot snapshot = planner.snapshot();
        List<Journey> found = snapshot.routing().orElseThrow().search(SearchMode.DEPART_AT,
                snapshot.timetable().keysWithCode("A"), snapshot.timetable().keysWithCode("B"),
                new ServiceDay(TODAY).at(seconds("7:55")), Duration.ofMinutes(15), 0, Duration.ofHours(4));
        return found.getFirst().rides().getFirst().trip().version();
    }

    private static final class StoppableRouter implements JourneyRouter {
        private final JourneyRouter router = new RaptorJourneyRouter();
        private final CountDownLatch searchStarted = new CountDownLatch(1);
        private final CountDownLatch searchMayFinish = new CountDownLatch(1);
        private RuntimeException buildFailure;
        private Error buildError;

        @Override
        public RoutingView build(Timetable timetable, Duration minimumTransfer) {
            if (buildFailure != null) {
                throw buildFailure;
            }
            if (buildError != null) {
                throw buildError;
            }
            return new StoppableView(router.build(timetable, minimumTransfer), searchStarted, searchMayFinish);
        }
    }

    private record StoppableView(RoutingView view, CountDownLatch started, CountDownLatch mayFinish)
            implements RoutingView {
        @Override
        public List<Journey> search(SearchMode mode, Set<StopKey> origins, Set<StopKey> destinations, Instant moment,
                                    Duration slice, int maximumTransfers, Duration maximumJourney) {
            started.countDown();
            try {
                assertThat(mayFinish.await(10, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException interrupted) {
                throw new IllegalStateException(interrupted);
            }
            return view.search(mode, origins, destinations, moment, slice, maximumTransfers, maximumJourney);
        }

        @Override
        public RoutingUsage usage() {
            return view.usage();
        }
    }
}
