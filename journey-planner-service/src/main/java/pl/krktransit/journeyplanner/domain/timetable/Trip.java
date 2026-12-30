package pl.krktransit.journeyplanner.domain.timetable;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

public record Trip(TripId id, String line, Optional<String> headsign, Optional<String> shapeId, List<StopVisit> visits,
                   TripTimes times, Set<LocalDate> days) {
    public Trip {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(line, "line");
        Objects.requireNonNull(headsign, "headsign");
        Objects.requireNonNull(shapeId, "shapeId");
        Objects.requireNonNull(times, "times");
        visits = List.copyOf(visits);
        days = Set.copyOf(days);
        requireOneCallPerTime(visits, times);
        requireIncreasingSequences(visits);
        requireStopsOfOwnVersion(id, visits);
    }

    public static boolean hasIncreasingSequences(List<StopVisit> visits) {
        for (int index = 1; index < visits.size(); index++) {
            if (visits.get(index).stopSequence() <= visits.get(index - 1).stopSequence()) {
                return false;
            }
        }
        return true;
    }

    public VersionId version() {
        return id.version();
    }

    public FeedId feed() {
        return id.version().feed();
    }

    public boolean runsOn(LocalDate date) {
        return days.contains(date);
    }

    public Trip onDays(Set<LocalDate> other) {
        return new Trip(id, line, headsign, shapeId, visits, times, other);
    }

    private static void requireOneCallPerTime(List<StopVisit> visits, TripTimes times) {
        if (visits.size() != times.calls()) {
            throw new IllegalArgumentException("trip needs one time pair per stop visit");
        }
    }

    private static void requireIncreasingSequences(List<StopVisit> visits) {
        if (!hasIncreasingSequences(visits)) {
            throw new IllegalArgumentException("stop sequence must increase along the trip");
        }
    }

    private static void requireStopsOfOwnVersion(TripId id, List<StopVisit> visits) {
        for (StopVisit visit : visits) {
            if (!visit.stop().version().equals(id.version())) {
                throw new IllegalArgumentException("trip calls at a stop of another version");
            }
        }
    }
}
