package pl.krktransit.journeyplanner.application.timetable;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import pl.krktransit.journeyplanner.application.port.ListedVersion;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

final class ListedFeeds {
    static final FeedId BUS = SyntheticTimetable.BUS;
    static final LocalDate TODAY = LocalDate.of(2027, 1, 12);
    static final ServiceWindow WINDOW = new ServiceWindow(TODAY);
    static final VersionId OLDEST = SyntheticTimetable.version(BUS, "oldest");
    static final VersionId OLDER = SyntheticTimetable.version(BUS, "older");
    static final VersionId CURRENT = SyntheticTimetable.version(BUS, "current");

    private static final Instant FIRST_PUBLICATION = Instant.parse("2027-01-11T22:00:00Z");
    private static final int TRIPS = 7;

    private ListedFeeds() { }

    static ListedVersion current(VersionId version, ListedVersion.State state, Map<LocalDate, Integer> days) {
        return new ListedVersion(version, publishedAt(version), Optional.empty(), state, days);
    }

    static ListedVersion current(VersionId version, Map<LocalDate, Integer> days) {
        return current(version, ListedVersion.State.READY, days);
    }

    static ListedVersion older(VersionId version, ListedVersion.State state, Map<LocalDate, Integer> days) {
        Instant publishedAt = publishedAt(version);
        return new ListedVersion(version, publishedAt, Optional.of(publishedAt.plusSeconds(86_400)), state, days);
    }

    static ListedVersion older(VersionId version, Map<LocalDate, Integer> days) {
        return older(version, ListedVersion.State.READY, days);
    }

    static Map<LocalDate, Integer> days(int first, int last) {
        Map<LocalDate, Integer> days = new TreeMap<>();
        for (int offset = first; offset <= last; offset++) {
            days.put(day(offset), TRIPS);
        }
        return days;
    }

    static LocalDate day(int offset) {
        return TODAY.plusDays(offset);
    }

    static FeedPlan plan(List<ListedVersion> listing, ServiceWindow window, Optional<LoadedDays> loaded,
                         VersionId... rejected) {
        Map<FeedId, LoadedDays> working = loaded.map(days -> Map.of(BUS, days)).orElse(Map.of());
        return new VersionChoice(List.of(BUS)).choose(listing, window, working, Set.of(rejected)).get(BUS);
    }

    static LoadedDays loadedFrom(ListedVersion... listing) {
        return plan(List.of(listing), WINDOW, Optional.empty()).result().orElseThrow();
    }

    static LoadedDays.Day withTrips(VersionId version) {
        return LoadedDays.Day.loaded(DayState.WITH_TRIPS, version);
    }

    static LoadedDays.Day missing(DayState state) {
        return LoadedDays.Day.missing(state);
    }

    private static Instant publishedAt(VersionId version) {
        return FIRST_PUBLICATION.plusSeconds(3_600L * List.of(OLDEST, OLDER, CURRENT).indexOf(version));
    }
}
