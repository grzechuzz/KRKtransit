package pl.krktransit.realtime.ingestion.application.collection;

import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import pl.krktransit.realtime.ingestion.domain.source.Endpoint;

final class FeedHealth {
    private final Endpoint endpoint;
    private final Map<PollResult.Outcome, AtomicLong> polls = counters(PollResult.Outcome.class);
    private final Map<EntityRejection, AtomicLong> rejections = counters(EntityRejection.class);
    private final AtomicLong observations = new AtomicLong();
    private volatile Instant lastPoll;
    private volatile Instant lastAdmit;
    private volatile int consecutiveFailures;
    private volatile FeedFreshness freshness;

    FeedHealth(Endpoint endpoint, Instant startedAt) {
        this.endpoint = endpoint;
        this.lastPoll = startedAt;
        this.lastAdmit = startedAt;
    }

    private static <E extends Enum<E>> Map<E, AtomicLong> counters(Class<E> type) {
        var counters = new EnumMap<E, AtomicLong>(type);
        for (E value : type.getEnumConstants()) counters.put(value, new AtomicLong());
        return counters;
    }

    void record(PollResult result, int failures, Instant at) {
        countPoll(result);
        result.freshness().ifPresent(value -> freshness = value);
        if (isAdmitted(result)) recordAdmission(result, at);
        consecutiveFailures = failures;
        lastPoll = at;
    }

    private void countPoll(PollResult result) {
        polls.get(result.outcome()).incrementAndGet();
        result.rejections().forEach((reason, count) -> rejections.get(reason).addAndGet(count));
    }

    private static boolean isAdmitted(PollResult result) {
        return result.outcome() == PollResult.Outcome.ADMITTED;
    }

    private void recordAdmission(PollResult result, Instant at) {
        observations.addAndGet(result.observations());
        lastAdmit = at;
    }

    FeedHealthSnapshot drain() {
        return new FeedHealthSnapshot(endpoint, drained(polls), drained(rejections), observations.getAndSet(0),
                lastPoll, lastAdmit, consecutiveFailures, Optional.ofNullable(freshness));
    }

    private static <E extends Enum<E>> Map<E, Long> drained(Map<E, AtomicLong> counters) {
        var values = new HashMap<E, Long>();
        counters.forEach((key, counter) -> values.put(key, counter.getAndSet(0)));
        return values;
    }
}
