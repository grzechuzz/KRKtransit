package pl.krktransit.publicapi.application.upcoming;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import pl.krktransit.publicapi.application.schedule.TripStop;

public record PredictedDelays(Map<Integer, Integer> secondsBySequence, String modelVersion) {
    public static final PredictedDelays NONE = new PredictedDelays(Map.of(), null);

    public PredictedDelays { secondsBySequence = Map.copyOf(secondsBySequence); }

    public PredictedDelays(Map<Integer, Integer> secondsBySequence) { this(secondsBySequence, null); }

    public boolean hasModelVersion() { return modelVersion != null; }

    public OptionalInt forSequence(int sequence) {
        var seconds = secondsBySequence.get(sequence);
        return seconds == null ? OptionalInt.empty() : OptionalInt.of(seconds);
    }

    public Optional<Instant> arrivalAt(TripStop stop, Instant scheduled) {
        var delay = forSequence(stop.sequence());
        return delay.isPresent() ? Optional.of(scheduled.plusSeconds(delay.getAsInt())) : Optional.empty();
    }
}
