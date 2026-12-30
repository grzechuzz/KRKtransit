package pl.krktransit.journeyplanner.domain.timetable;

import java.util.Comparator;
import java.util.Objects;

public record FeedId(String cityId, String sourceId) implements Comparable<FeedId> {
    private static final Comparator<FeedId> ORDER = Comparator.comparing(FeedId::cityId).thenComparing(FeedId::sourceId);

    public FeedId {
        Objects.requireNonNull(cityId, "cityId");
        Objects.requireNonNull(sourceId, "sourceId");
        if (cityId.isBlank() || sourceId.isBlank()) {
            throw new IllegalArgumentException("feed id parts must not be blank");
        }
    }

    public String name() {
        return cityId + ":" + sourceId;
    }

    @Override
    public int compareTo(FeedId other) {
        return ORDER.compare(this, other);
    }
}
