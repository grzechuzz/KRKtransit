package pl.krktransit.journeyplanner.application.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.at;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.request;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.DEPART_AT;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.DAY;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@Timeout(30)
class SearchPoolTest {
    private static final Logger ROOT = Logger.getLogger("");
    private static final SearchRequest HELD = request(DEPART_AT, "HELD", "B", at("13:00"));
    private static final SearchRequest TESTED = request(DEPART_AT, "A", "B", at("13:00"));
    private static final String SECRET = "stop-287-04";

    private final SearchedPlanner planner = new SearchedPlanner().publishAll().refresh();
    private final CountDownLatch bothThreadsBusy = new CountDownLatch(2);
    private final CountDownLatch release = new CountDownLatch(1);
    private final BlockingQueue<SearchOutcome> heldReplies = new LinkedBlockingQueue<>();
    private final BlockingQueue<SearchOutcome> replies = new LinkedBlockingQueue<>();
    private final AtomicBoolean callerGone = new AtomicBoolean();
    private final RecordedLog log = new RecordedLog();
    private BiFunction<SearchRequest, SearchBudget, SearchResult> tested = planner::search;
    private final SearchPool pool = new SearchPool(this::compute, planner.nanoTime);

    @BeforeEach
    void recordLog() {
        ROOT.addHandler(log);
    }

    @AfterEach
    void stop() {
        release.countDown();
        pool.close();
        planner.close();
        ROOT.removeHandler(log);
    }

    @Test
    void twoAreComputedFourWaitAndTheSeventhIsRefusedAtOnce() throws InterruptedException {
        fillPool();

        assertThatThrownBy(() -> pool.submit(TESTED, callerGone::get, replies::add)).isInstanceOf(PlannerBusy.class);

        SearchLoad load = pool.drainLoad();
        assertOccupancy(load, 2, 4);
        assertThat(load.inFlightLimit()).isEqualTo(2);
        assertThat(load.queueLimit()).isEqualTo(4);
        assertThat(load.totals().refusedAsBusy()).isEqualTo(1);
        assertThat(load.totals().searches()).isZero();
        release.countDown();
        awaitHeldReplies(6);
        assertThat(pool.drainLoad().totals().searches()).isEqualTo(6);
        assertThat(replies).isEmpty();
    }

    @Test
    void disconnectedCallersKeepTheirPlacesUntilTheComputationEnds() throws InterruptedException {
        fillPool();
        callerGone.set(true);

        assertThatThrownBy(() -> pool.submit(TESTED, callerGone::get, replies::add)).isInstanceOf(PlannerBusy.class);
        assertOccupancy(pool.drainLoad(), 2, 4);
        assertThat(heldReplies).isEmpty();

        release.countDown();
        awaitHeldReplies(6);
    }

    @Test
    void requestDisconnectedInTheQueueEndsRightAfterItIsPickedUp() throws InterruptedException {
        occupyBothThreads();
        pool.submit(TESTED, callerGone::get, replies::add);
        callerGone.set(true);
        assertOccupancy(pool.drainLoad(), 2, 1);

        release.countDown();

        assertThat(answer().status()).isEqualTo(SearchStatus.SEARCH_LIMIT_REACHED);
        assertThat(planner.slices).isEmpty();
        assertThat(pool.drainLoad().totals().timedOut()).isZero();
    }

    @Test
    void disconnectedSearchStopsBeforeTheNextSlice() throws InterruptedException {
        planner.afterSlice = () -> callerGone.set(true);

        pool.submit(TESTED, callerGone::get, replies::add);

        assertThat(answer().incompleteRange()).isTrue();
        assertThat(planner.slices).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({"1499, OK, 0", "1500, SEARCH_LIMIT_REACHED, 1"})
    void timeInTheQueueCountsTowardsTheBudget(long waitedMillis, SearchStatus status, long timedOut)
            throws InterruptedException {
        occupyBothThreads();
        pool.submit(TESTED, callerGone::get, replies::add);
        planner.nanoTime.advance(Duration.ofMillis(waitedMillis));

        release.countDown();

        assertThat(answer().status()).isEqualTo(status);
        assertThat(pool.drainLoad().totals().timedOut()).isEqualTo(timedOut);
    }

    @Test
    void timetableEndingBeforeTheRangeIsNotATimeout() throws InterruptedException {
        planner.exhaustBudgetAfter(3);

        pool.submit(request(DEPART_AT, "A", "B", at(DAY.plusDays(13), "23:20")), callerGone::get, replies::add);

        assertThat(answer().incompleteRange()).isTrue();
        assertThat(planner.slices).hasSize(3);
        assertThat(pool.drainLoad().totals().timedOut()).isZero();
    }

    @Test
    void failureFreesThePlaceAndItsMessageIsNotLogged() throws InterruptedException {
        tested = (request, budget) -> {
            throw new IllegalStateException("no such stop: " + SECRET);
        };

        pool.submit(TESTED, callerGone::get, replies::add);
        pool.submit(TESTED, callerGone::get, replies::add);

        assertThat(reply()).isInstanceOf(SearchOutcome.Failed.class);
        assertThat(reply()).isInstanceOf(SearchOutcome.Failed.class);
        assertLoggedSafely(IllegalStateException.class);
        assertThat(pool.drainLoad().totals().failed()).isEqualTo(2);
        assertWholePoolIsUsable();
    }

    @Test
    void errorLeavesTheThreadButFreesThePlace() throws InterruptedException {
        tested = (request, budget) -> {
            throw new AssertionError("broken at " + SECRET);
        };

        pool.submit(TESTED, callerGone::get, replies::add);

        assertThat(reply()).isInstanceOf(SearchOutcome.Failed.class);
        assertLoggedSafely(AssertionError.class);
        assertThat(pool.drainLoad().totals().failed()).isEqualTo(1);
        assertWholePoolIsUsable();
    }

    @Test
    void failingReplyIsLoggedWithoutItsMessageAndFreesThePlace() throws InterruptedException {
        pool.submit(TESTED, callerGone::get, outcome -> {
            throw new IllegalArgumentException("cannot send " + SECRET);
        });

        assertLoggedSafely(IllegalArgumentException.class);
        assertThat(pool.drainLoad().totals().failed()).isZero();
        assertWholePoolIsUsable();
    }

    @Test
    void requestRefusedByTheSearchIsNeitherASearchNorAFailure() throws InterruptedException {
        pool.submit(request(DEPART_AT, "MISSING", "B", at("13:00")), callerGone::get, replies::add);

        assertThat(reply()).isEqualTo(new SearchOutcome.Refused(SearchRejected.Reason.UNKNOWN_STOP));
        SearchTotals totals = pool.drainLoad().totals();
        assertThat(totals.searches()).isZero();
        assertThat(totals.failed()).isZero();
        assertThat(log.records).isEmpty();
    }

    @Test
    void closingRefusesNewRequestsAndWaitsForAcceptedOnes() throws InterruptedException {
        fillPool();
        CompletableFuture<Integer> repliesAtClose = new CompletableFuture<>();
        Thread closing = Thread.ofPlatform().start(() -> {
            pool.close();
            repliesAtClose.complete(heldReplies.size());
        });
        awaitWaiting(closing);

        assertThatThrownBy(() -> pool.submit(TESTED, callerGone::get, replies::add)).isInstanceOf(PlannerBusy.class);
        release.countDown();

        assertThat(repliesAtClose.join()).isEqualTo(6);
    }

    private SearchResult compute(SearchRequest request, SearchBudget budget) {
        if (!request.equals(HELD)) {
            return tested.apply(request, budget);
        }
        bothThreadsBusy.countDown();
        awaitRelease();
        return SearchResult.withoutSearching(SearchStatus.STOP_NOT_SERVED, List.of(), Optional.empty());
    }

    private void awaitRelease() {
        try {
            assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }

    private void fillPool() throws InterruptedException {
        occupyBothThreads();
        submitHeld(4);
    }

    private void occupyBothThreads() throws InterruptedException {
        submitHeld(2);
        assertThat(bothThreadsBusy.await(10, TimeUnit.SECONDS)).isTrue();
    }

    private void submitHeld(int count) {
        IntStream.range(0, count).forEach(_ -> pool.submit(HELD, callerGone::get, heldReplies::add));
    }

    private void assertWholePoolIsUsable() throws InterruptedException {
        fillPool();
        assertOccupancy(pool.drainLoad(), 2, 4);
        assertThatThrownBy(() -> pool.submit(TESTED, callerGone::get, replies::add)).isInstanceOf(PlannerBusy.class);
        release.countDown();
        awaitHeldReplies(6);
    }

    private static void assertOccupancy(SearchLoad load, int inFlight, int queued) {
        assertThat(load.inFlight()).isEqualTo(inFlight);
        assertThat(load.queued()).isEqualTo(queued);
    }

    private void awaitHeldReplies(int count) throws InterruptedException {
        for (int received = 0; received < count; received++) {
            assertThat(heldReplies.poll(10, TimeUnit.SECONDS)).isInstanceOf(SearchOutcome.Answered.class);
        }
    }

    private SearchOutcome reply() throws InterruptedException {
        return replies.poll(10, TimeUnit.SECONDS);
    }

    private SearchResult answer() throws InterruptedException {
        SearchOutcome outcome = reply();
        assertThat(outcome).isInstanceOf(SearchOutcome.Answered.class);
        return ((SearchOutcome.Answered) outcome).result();
    }

    private void assertLoggedSafely(Class<? extends Throwable> failure) throws InterruptedException {
        LogRecord logged = log.records.poll(10, TimeUnit.SECONDS);
        assertThat(logged).isNotNull();
        assertThat(logged.getMessage()).contains(failure.getName(), "SearchPoolTest").doesNotContain(SECRET);
        assertThat(logged.getThrown()).isNull();
    }

    private static void awaitWaiting(Thread thread) {
        while (thread.getState() != Thread.State.TIMED_WAITING) {
            assertThat(thread.isAlive()).isTrue();
            Thread.onSpinWait();
        }
    }

    private static final class RecordedLog extends Handler {
        private final BlockingQueue<LogRecord> records = new LinkedBlockingQueue<>();

        @Override
        public void publish(LogRecord logged) {
            if (logged.getLoggerName().startsWith("pl.krktransit.")) {
                records.add(logged);
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }
}
