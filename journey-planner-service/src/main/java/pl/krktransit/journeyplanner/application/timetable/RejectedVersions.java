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
    private final Map<VersionId, Neighbours> withoutRoom = new HashMap<>();

    private record Neighbours(VersionId current, Map<FeedId, LoadedDays> others) {
    }

    public Set<VersionId> stillRejected(List<ListedVersion> listing, Map<FeedId, LoadedDays> working) {
        forgetVanished(listing);
        forgetWithNewNeighbours(listing, working);
        Set<VersionId> rejected = new HashSet<>(unusable);
        rejected.addAll(withoutRoom.keySet());
        return Set.copyOf(rejected);
    }

    void rejectForGood(VersionId version) {
        unusable.add(version);
    }

    void rejectWithoutRoom(VersionId version, VersionId current, Map<FeedId, LoadedDays> others) {
        withoutRoom.put(version, new Neighbours(current, Map.copyOf(others)));
    }

    private void forgetVanished(List<ListedVersion> listing) {
        Set<VersionId> listed = listing.stream().map(ListedVersion::version).collect(Collectors.toSet());
        Set<FeedId> feeds = listed.stream().map(VersionId::feed).collect(Collectors.toSet());
        Predicate<VersionId> vanished = version -> feeds.contains(version.feed()) && !listed.contains(version);
        unusable.removeIf(vanished);
        withoutRoom.keySet().removeIf(vanished);
    }

    private void forgetWithNewNeighbours(List<ListedVersion> listing, Map<FeedId, LoadedDays> working) {
        Set<VersionId> current = listing.stream().filter(ListedVersion::current).map(ListedVersion::version)
                .collect(Collectors.toSet());
        withoutRoom.entrySet().removeIf(entry -> !current.contains(entry.getValue().current())
                || !entry.getValue().others().equals(others(entry.getKey(), working)));
    }

    private static Map<FeedId, LoadedDays> others(VersionId version, Map<FeedId, LoadedDays> sets) {
        Map<FeedId, LoadedDays> others = new HashMap<>(sets);
        others.remove(version.feed());
        return others;
    }
}
