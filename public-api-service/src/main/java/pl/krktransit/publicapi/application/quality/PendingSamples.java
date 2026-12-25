package pl.krktransit.publicapi.application.quality;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class PendingSamples {
    private final int maximum;
    private final Duration maximumAge;
    private final Map<TargetKey, List<Sample>> pending = new HashMap<>();
    private final Map<TargetKey, Instant> arrived = new HashMap<>();
    private volatile int size;

    PendingSamples(int maximum, Duration maximumAge) {
        this.maximum = maximum;
        this.maximumAge = maximumAge;
    }

    boolean add(Sample sample) {
        if (isFull()) return false;
        pending.computeIfAbsent(sample.target(), target -> new ArrayList<>()).add(sample);
        size++;
        return true;
    }

    boolean hasArrived(TargetKey target) { return arrived.containsKey(target); }

    Resolution resolve(ObservedArrival arrival) {
        arrived.put(arrival.target(), arrival.eventTime());
        var samples = Objects.requireNonNullElse(pending.remove(arrival.target()), List.<Sample>of());
        if (samples.isEmpty()) return Resolution.NONE;
        size -= samples.size();
        if (arrival.estimated()) return new Resolution(List.of(), 0, samples.size());
        var resolved = samples.stream().filter(sample -> sample.precedes(arrival)).toList();
        return new Resolution(resolved, samples.size() - resolved.size(), 0);
    }

    int expire(Instant now) {
        var oldest = now.minus(maximumAge);
        arrived.values().removeIf(time -> time.isBefore(oldest));
        int before = size;
        pending.values().forEach(samples -> samples.removeIf(sample -> sample.sampledAt().isBefore(oldest)));
        pending.values().removeIf(List::isEmpty);
        size = pending.values().stream().mapToInt(List::size).sum();
        return before - size;
    }

    int size() { return size; }

    private boolean isFull() { return size >= maximum; }

    record Resolution(List<Sample> resolved, int late, int estimated) {
        static final Resolution NONE = new Resolution(List.of(), 0, 0);

        Resolution { resolved = List.copyOf(resolved); }
    }
}
