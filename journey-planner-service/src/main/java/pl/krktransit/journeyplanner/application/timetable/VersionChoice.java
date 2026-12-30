package pl.krktransit.journeyplanner.application.timetable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import pl.krktransit.journeyplanner.application.port.ListedVersion;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

public record VersionChoice(List<FeedId> feeds) {
    public VersionChoice {
        feeds = List.copyOf(feeds);
    }

    public Map<FeedId, FeedPlan> choose(List<ListedVersion> listing, ServiceWindow window,
                                        Map<FeedId, LoadedDays> loaded, Set<VersionId> rejected) {
        Map<FeedId, FeedPlan> plans = new LinkedHashMap<>();
        for (FeedId feed : feeds) {
            Optional<LoadedDays> previous = Optional.ofNullable(loaded.get(feed));
            plans.put(feed, new FeedChoice(feed, versionsOf(feed, listing), window, previous, rejected).plan());
        }
        return Collections.unmodifiableMap(plans);
    }

    private static List<ListedVersion> versionsOf(FeedId feed, List<ListedVersion> listing) {
        return listing.stream().filter(listed -> listed.version().feed().equals(feed)).toList();
    }
}
