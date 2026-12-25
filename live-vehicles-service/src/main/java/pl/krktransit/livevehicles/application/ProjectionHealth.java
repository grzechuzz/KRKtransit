package pl.krktransit.livevehicles.application;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import pl.krktransit.livevehicles.domain.SourceId;

public final class ProjectionHealth {
    private final Map<SourceId, Instant> lastConsumed = new ConcurrentHashMap<>();
    private volatile Instant lastCycle;

    public ProjectionHealth(Set<SourceId> sources, Instant startedAt) {
        sources.forEach(source -> lastConsumed.put(source, startedAt));
        lastCycle = startedAt;
    }

    public void cycled(Instant at) { lastCycle = at; }

    public void consumed(SourceId source, Instant entryTime) { lastConsumed.put(source, entryTime); }

    public Instant lastCycle() { return lastCycle; }

    public Map<SourceId, Instant> lastConsumed() { return Map.copyOf(lastConsumed); }
}
