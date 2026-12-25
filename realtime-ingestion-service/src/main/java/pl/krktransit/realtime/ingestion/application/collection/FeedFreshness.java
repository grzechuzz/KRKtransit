package pl.krktransit.realtime.ingestion.application.collection;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import pl.krktransit.realtime.ingestion.domain.observation.ObservationOrigin;
import pl.krktransit.realtime.ingestion.domain.observation.RealtimeObservation;
import pl.krktransit.realtime.ingestion.domain.observation.TripUpdateObservation;
import pl.krktransit.realtime.ingestion.domain.observation.VehicleObservation;

public record FeedFreshness(Long headerTimestamp, Long newestEntityTimestamp, int timedEntities, int staleEntities) {
    static final long STALE_AFTER_SECONDS = 120;

    static Optional<FeedFreshness> of(List<RealtimeObservation> observations) {
        if (observations.isEmpty()) return Optional.empty();
        var origin = observations.getFirst().origin();
        var timestamps = entityTimestamps(observations);
        return Optional.of(new FeedFreshness(origin.feedTimestamp(), newest(timestamps), timestamps.size(),
                staleCount(timestamps, staleBefore(origin))));
    }

    private static List<Long> entityTimestamps(List<RealtimeObservation> observations) {
        return observations.stream().map(FeedFreshness::timestamp).filter(Objects::nonNull).toList();
    }

    private static Long timestamp(RealtimeObservation observation) {
        return switch (observation) {
            case VehicleObservation vehicle -> vehicle.timestamp();
            case TripUpdateObservation update -> update.timestamp();
        };
    }

    private static Long newest(List<Long> timestamps) {
        return timestamps.stream().max(Long::compare).orElse(null);
    }

    private static long staleBefore(ObservationOrigin origin) {
        return origin.fetchedAt().getEpochSecond() - STALE_AFTER_SECONDS;
    }

    private static int staleCount(List<Long> timestamps, long staleBefore) {
        return (int) timestamps.stream().filter(timestamp -> timestamp < staleBefore).count();
    }

    public Optional<Double> staleRatio() {
        if (!hasTimedEntities()) return Optional.empty();
        return Optional.of((double) staleEntities / timedEntities);
    }

    private boolean hasTimedEntities() { return timedEntities > 0; }
}
