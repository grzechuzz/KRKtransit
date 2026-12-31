package pl.krktransit.journeyplanner.application.timetable;

import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BinaryOperator;
import java.util.stream.Collectors;
import pl.krktransit.journeyplanner.application.port.ListedVersion;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;

public final class RefreshHistory {
    private static final BinaryOperator<ListedVersion> NEWEST = BinaryOperator.maxBy(
            Comparator.comparing(ListedVersion::publishedAt).thenComparing(listed -> listed.version().hash()));

    private record Listing(Instant readAt, Map<FeedId, ListedVersion> current) {
    }

    private final Map<FeedId, Integer> failedCycles = new ConcurrentHashMap<>();
    private volatile Optional<Listing> listing = Optional.empty();

    public Optional<Instant> listedAt() {
        return listing.map(Listing::readAt);
    }

    public Optional<ListedVersion> currentVersion(FeedId feed) {
        return listing.map(read -> read.current().get(feed));
    }

    public int drainFailures(FeedId feed) {
        return Objects.requireNonNullElse(failedCycles.remove(feed), 0);
    }

    void listed(Instant readAt, List<ListedVersion> versions) {
        listing = Optional.of(new Listing(readAt, versions.stream().filter(ListedVersion::current)
                .collect(Collectors.toUnmodifiableMap(listed -> listed.version().feed(), listed -> listed, NEWEST))));
    }

    void failed(Collection<FeedId> feeds) {
        feeds.forEach(feed -> failedCycles.merge(feed, 1, Integer::sum));
    }
}
