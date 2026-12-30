package pl.krktransit.journeyplanner.domain.timetable;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

final class StopKeys {
    private record CodeInVersion(VersionId version, String code) {
    }

    private record IdInVersion(VersionId version, String stopId) {
    }

    private StopKeys() {
    }

    static Map<Stop, StopKey> assign(Collection<Stop> stops) {
        requireDistinctIds(stops);
        Set<CodeInVersion> repeated = repeatedCodes(stops);
        Map<Stop, StopKey> keys = HashMap.newHashMap(stops.size());
        stops.forEach(stop -> keys.put(stop, keyOf(stop, repeated)));
        return keys;
    }

    private static void requireDistinctIds(Collection<Stop> stops) {
        Set<IdInVersion> seen = HashSet.newHashSet(stops.size());
        for (Stop stop : stops) {
            if (!seen.add(new IdInVersion(stop.version(), stop.stopId()))) {
                throw new IllegalArgumentException("stop listed twice in one version: " + stop.stopId());
            }
        }
    }

    private static Set<CodeInVersion> repeatedCodes(Collection<Stop> stops) {
        Set<CodeInVersion> seen = new HashSet<>();
        Set<CodeInVersion> repeated = new HashSet<>();
        for (Stop stop : stops) {
            stop.code().map(code -> new CodeInVersion(stop.version(), code))
                    .filter(code -> !seen.add(code))
                    .ifPresent(repeated::add);
        }
        return repeated;
    }

    private static StopKey keyOf(Stop stop, Set<CodeInVersion> repeated) {
        Optional<String> usable = stop.code()
                .filter(code -> !repeated.contains(new CodeInVersion(stop.version(), code)));
        return usable.map(code -> StopKey.shared(stop.version().feed(), code))
                .orElseGet(() -> StopKey.local(stop.version(), stop.stopId()));
    }
}
