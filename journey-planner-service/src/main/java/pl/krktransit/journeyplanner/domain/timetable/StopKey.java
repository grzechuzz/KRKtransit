package pl.krktransit.journeyplanner.domain.timetable;

import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;

public record StopKey(FeedId feed, Optional<String> hash, String value) implements Comparable<StopKey> {
    private static final Comparator<StopKey> ORDER = Comparator.comparing(StopKey::feed)
            .thenComparing(key -> key.hash().orElse("")).thenComparing(StopKey::value);

    public StopKey {
        Objects.requireNonNull(feed, "feed");
        Objects.requireNonNull(hash, "hash");
        Objects.requireNonNull(value, "value");
    }

    public static StopKey shared(FeedId feed, String code) {
        return new StopKey(feed, Optional.empty(), code);
    }

    public static StopKey local(VersionId version, String stopId) {
        return new StopKey(version.feed(), Optional.of(version.hash()), stopId);
    }

    @Override
    public int compareTo(StopKey other) {
        return ORDER.compare(this, other);
    }
}
