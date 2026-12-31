package pl.krktransit.journeyplanner.application.search;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import pl.krktransit.journeyplanner.application.timetable.FailureSite;

public final class SearchPool implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(SearchPool.class.getName());
    private static final int THREADS = 2;
    private static final int QUEUE_LIMIT = 4;
    private static final Duration BUDGET = Duration.ofMillis(1500);
    private static final Duration CLOSING = Duration.ofSeconds(5);

    private final BiFunction<SearchRequest, SearchBudget, SearchResult> search;
    private final Clock clock;
    private final SearchCounters counters = new SearchCounters();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(THREADS, THREADS, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(QUEUE_LIMIT), Thread.ofPlatform().name("journey-search-", 1)
            .uncaughtExceptionHandler((_, failure) -> log("Search thread ended", failure)).factory());

    public SearchPool(BiFunction<SearchRequest, SearchBudget, SearchResult> search, Clock clock) {
        this.search = Objects.requireNonNull(search, "search");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public void submit(SearchRequest request, BooleanSupplier callerGone, Consumer<SearchOutcome> reply) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(reply, "reply");
        SearchBudget budget = SearchBudget.startingNow(clock, BUDGET, callerGone);
        try {
            workers.execute(() -> run(request, budget, reply));
        } catch (RejectedExecutionException _) {
            counters.refusedAsBusy();
            throw new PlannerBusy();
        }
    }

    public void answerFailed() {
        counters.answerFailed();
    }

    public SearchLoad drainLoad() {
        return new SearchLoad(workers.getActiveCount(), THREADS, workers.getQueue().size(), QUEUE_LIMIT,
                counters.drain());
    }

    @Override
    public void close() {
        workers.shutdown();
        try {
            if (!workers.awaitTermination(CLOSING.toSeconds(), TimeUnit.SECONDS)) {
                workers.shutdownNow();
            }
        } catch (InterruptedException _) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private void run(SearchRequest request, SearchBudget budget, Consumer<SearchOutcome> reply) {
        Instant started = clock.instant();
        SearchOutcome outcome = new SearchOutcome.Failed();
        try {
            outcome = compute(request, budget);
        } finally {
            Instant ended = clock.instant();
            counters.ended(outcome, Duration.between(started, ended), !ended.isBefore(budget.deadline()));
            deliver(outcome, reply);
        }
    }

    private SearchOutcome compute(SearchRequest request, SearchBudget budget) {
        try {
            return new SearchOutcome.Answered(search.apply(request, budget));
        } catch (SearchRejected refusal) {
            return new SearchOutcome.Refused(refusal.reason());
        } catch (RuntimeException failure) {
            log("Search failed", failure);
            return new SearchOutcome.Failed();
        }
    }

    private static void deliver(SearchOutcome outcome, Consumer<SearchOutcome> reply) {
        try {
            reply.accept(outcome);
        } catch (RuntimeException failure) {
            log("Search reply failed", failure);
        }
    }

    private static void log(String event, Throwable failure) {
        FailureSite site = FailureSite.of(failure);
        LOG.log(System.Logger.Level.WARNING, event + ": exception=" + site.type() + " at=" + site.place());
    }
}
