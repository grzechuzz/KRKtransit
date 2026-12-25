package pl.krktransit.stopevents.application.processing;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import pl.krktransit.stopevents.domain.source.SourceId;

public final class DetectionHealth {
    private final AtomicLong stored = new AtomicLong();
    private final Map<SourceId, Instant> lastConsumed = new ConcurrentHashMap<>();
    private volatile Instant lastCycle;
    private volatile Instant lastStored;

    public DetectionHealth(Set<SourceId> sources, Instant startedAt) {
        sources.forEach(source -> lastConsumed.put(source, startedAt));
        lastCycle = startedAt;
        lastStored = startedAt;
    }

    public void cycled(Instant at) { lastCycle = at; }

    public void consumed(SourceId source, Instant entryTime) { lastConsumed.put(source, entryTime); }

    public void stored(int events, Instant at) {
        if (!storedAny(events)) return;
        stored.addAndGet(events);
        lastStored = at;
    }

    private static boolean storedAny(int events) { return events > 0; }

    public DetectionSnapshot drain() {
        return new DetectionSnapshot(stored.getAndSet(0), lastCycle, lastStored, Map.copyOf(lastConsumed));
    }
}
