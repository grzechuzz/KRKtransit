package pl.krktransit.journeyplanner.application.timetable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import pl.krktransit.journeyplanner.application.port.ListedVersion;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

public final class RejectedVersions {
    private final Set<VersionId> unusable = new HashSet<>();
    private final Map<VersionId, Map<FeedId, LoadedDays>> withoutRoom = new HashMap<>();

    public Set<VersionId> stillRejected(List<ListedVersion> listing, Map<FeedId, LoadedDays> working) {
        forgetVanished(listing);
        withoutRoom.entrySet().removeIf(entry -> !entry.getValue().equals(others(entry.getKey(), working)));
        Set<VersionId> rejected = new HashSet<>(unusable);
        rejected.addAll(withoutRoom.keySet());
        return Set.copyOf(rejected);
    }

    void rejectForGood(VersionId version) {
        unusable.add(version);
    }

    void rejectUntilAnotherFeedChanges(VersionId version, Map<FeedId, LoadedDays> others) {
        withoutRoom.put(version, Map.copyOf(others));
    }

    private void forgetVanished(List<ListedVersion> listing) {
        Set<VersionId> listed = listing.stream().map(ListedVersion::version).collect(Collectors.toSet());
        Set<FeedId> feeds = listed.stream().map(VersionId::feed).collect(Collectors.toSet());
        Predicate<VersionId> vanished = version -> feeds.contains(version.feed()) && !listed.contains(version);
        unusable.removeIf(vanished);
        withoutRoom.keySet().removeIf(vanished);
    }

    private static Map<FeedId, LoadedDays> others(VersionId version, Map<FeedId, LoadedDays> sets) {
        Map<FeedId, LoadedDays> others = new HashMap<>(sets);
        others.remove(version.feed());
        return others;
    }
}
