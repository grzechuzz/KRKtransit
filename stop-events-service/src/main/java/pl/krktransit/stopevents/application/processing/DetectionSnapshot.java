package pl.krktransit.stopevents.application.processing;

import java.time.Instant;
import java.util.Map;
import pl.krktransit.stopevents.domain.source.SourceId;

public record DetectionSnapshot(long stored, Instant lastCycle, Instant lastStored,
                                Map<SourceId, Instant> lastConsumed) {
    public DetectionSnapshot {
        lastConsumed = Map.copyOf(lastConsumed);
    }
}
