package pl.krktransit.publicapi.application.quality;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

final class PendingSamples {
    private final int maximum;
    private final Duration maximumAge;
    private final Map<TargetKey, List<Sample>> pending = new HashMap<>();
    private final Map<TargetKey, Instant> arrived = new HashMap<>();
    private final Set<TargetKey> estimatedOnly = new HashSet<>();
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
        if (arrival.estimated()) return awaitCorrection(arrival.target());
        estimatedOnly.remove(arrival.target());
        var samples = Objects.requireNonNullElse(pending.remove(arrival.target()), List.<Sample>of());
        size -= samples.size();
        var resolved = samples.stream().filter(sample -> sample.precedes(arrival)).toList();
        return new Resolution(resolved, samples.size() - resolved.size());
    }

    Expiry expire(Instant now) {
        var oldest = now.minus(maximumAge);
        int expired = 0;
        int estimated = 0;
        for (var entry : pending.entrySet()) {
            int removed = removeOlder(entry.getValue(), oldest);
            if (estimatedOnly.contains(entry.getKey())) estimated += removed;
            else expired += removed;
        }
        pending.values().removeIf(List::isEmpty);
        forgetArrivalsBefore(oldest);
        size = pending.values().stream().mapToInt(List::size).sum();
        return new Expiry(expired, estimated);
    }

    int size() { return size; }

    private Resolution awaitCorrection(TargetKey target) {
        estimatedOnly.add(target);
        return Resolution.NONE;
    }

    private void forgetArrivalsBefore(Instant oldest) {
        arrived.entrySet().removeIf(arrival -> canForget(arrival, oldest));
        estimatedOnly.removeIf(target -> !arrived.containsKey(target));
    }

    private boolean canForget(Map.Entry<TargetKey, Instant> arrival, Instant oldest) {
        return arrival.getValue().isBefore(oldest) && !pending.containsKey(arrival.getKey());
    }

    private static int removeOlder(List<Sample> samples, Instant oldest) {
        int before = samples.size();
        samples.removeIf(sample -> sample.sampledAt().isBefore(oldest));
        return before - samples.size();
    }

    private boolean isFull() { return size >= maximum; }

    record Resolution(List<Sample> resolved, int late) {
        static final Resolution NONE = new Resolution(List.of(), 0);

        Resolution { resolved = List.copyOf(resolved); }
    }

    record Expiry(int expired, int estimated) {}
}
