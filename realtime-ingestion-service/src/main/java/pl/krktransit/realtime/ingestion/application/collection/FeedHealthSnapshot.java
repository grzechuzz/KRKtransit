package pl.krktransit.realtime.ingestion.application.collection;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import pl.krktransit.realtime.ingestion.domain.source.Endpoint;

public record FeedHealthSnapshot(Endpoint endpoint, Map<PollResult.Outcome, Long> polls,
                                 Map<EntityRejection, Long> rejections, long observations, Instant lastPoll,
                                 Instant lastAdmit, int consecutiveFailures, Optional<FeedFreshness> freshness) {
    public FeedHealthSnapshot {
        polls = Map.copyOf(polls);
        rejections = Map.copyOf(rejections);
    }
}
