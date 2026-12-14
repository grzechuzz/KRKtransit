package pl.krktransit.stopevents.domain.state;

import java.time.Instant;
import pl.krktransit.stopevents.domain.event.DetectionMethod;

public record SavedStop(int delaySeconds, Instant eventTime, DetectionMethod method) {
    public boolean sequenceEstimate() { return method == DetectionMethod.SEQ_JUMP; }
    public boolean methodKnown() { return method != null; }
}
