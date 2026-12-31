package pl.krktransit.journeyplanner.domain.timetable;

import java.util.Objects;

public record VersionId(FeedId feed, String hash) {
    public VersionId {
        Objects.requireNonNull(feed, "feed");
        Objects.requireNonNull(hash, "hash");
        if (hash.isBlank()) {
            throw new IllegalArgumentException("version hash must not be blank");
        }
    }
}
