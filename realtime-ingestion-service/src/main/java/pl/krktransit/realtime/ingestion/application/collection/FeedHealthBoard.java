package pl.krktransit.realtime.ingestion.application.collection;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import pl.krktransit.realtime.ingestion.domain.source.Endpoint;

public final class FeedHealthBoard {
    private final Map<Endpoint, FeedHealth> feeds = new LinkedHashMap<>();
    private final Clock clock;

    public FeedHealthBoard(List<Endpoint> endpoints, Clock clock) {
        this.clock = clock;
        endpoints.forEach(endpoint -> feeds.put(endpoint, new FeedHealth(endpoint, clock.instant())));
    }

    public void record(Endpoint endpoint, PollResult result, int consecutiveFailures) {
        Optional.ofNullable(feeds.get(endpoint))
                .ifPresent(feed -> feed.record(result, consecutiveFailures, clock.instant()));
    }

    public List<FeedHealthSnapshot> drain() {
        return feeds.values().stream().map(FeedHealth::drain).toList();
    }
}
