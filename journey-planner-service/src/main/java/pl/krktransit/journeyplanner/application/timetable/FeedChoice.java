package pl.krktransit.journeyplanner.application.timetable;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import pl.krktransit.journeyplanner.application.port.ListedVersion;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

record FeedChoice(FeedId feed, List<ListedVersion> versions, ServiceWindow window, Optional<LoadedDays> previous,
                  Set<VersionId> rejected) {
    private static final Comparator<ListedVersion> BY_PUBLICATION =
            Comparator.comparing(ListedVersion::publishedAt).thenComparing(listed -> listed.version().hash());

    FeedPlan plan() {
        return versions.stream().filter(ListedVersion::current).max(BY_PUBLICATION)
                .map(this::planFor).orElseGet(this::keepPrevious);
    }

    private FeedPlan planFor(ListedVersion current) {
        return switch (current.state()) {
            case READY -> planForReady(current);
            case NOT_READY, UNKNOWN -> keepPrevious();
            case NO_CALENDAR -> new FeedPlan.Unavailable(feed);
        };
    }

    private FeedPlan planForReady(ListedVersion current) {
        FeedPlan.Load load = new FeedPlan.Load(targetWith(current));
        return rejected.contains(current.version()) ? load.afterFailure(previous) : load;
    }

    private FeedPlan keepPrevious() {
        return FeedPlan.keepOrGiveUp(feed,
                previous.flatMap(loaded -> loaded.keptOn(window.dates(), date -> knownStateOf(loaded, date))));
    }

    private static DayState knownStateOf(LoadedDays loaded, LocalDate date) {
        LoadedDays.Day known = loaded.days().get(date);
        return known == null ? DayState.NOT_LOADED : known.state();
    }

    private LoadedDays targetWith(ListedVersion current) {
        NavigableMap<LocalDate, LoadedDays.Day> days = new TreeMap<>();
        window.dates().forEach(date -> days.put(date, dayWith(current, date)));
        return new LoadedDays(current.version(), days);
    }

    private LoadedDays.Day dayWith(ListedVersion current, LocalDate date) {
        if (contains(current, date)) {
            return dayFrom(current, date);
        }
        return window.isFuture(date) ? LoadedDays.Day.missing(DayState.NOT_COVERED) : dayWithoutCurrent(date);
    }

    private LoadedDays.Day dayWithoutCurrent(LocalDate date) {
        return newestUsableOlderWith(date).map(older -> dayFrom(older, date))
                .or(() -> previous.flatMap(loaded -> loaded.loadedDay(date)))
                .orElseGet(() -> LoadedDays.Day.missing(stateWithoutUsableVersion(date)));
    }

    private Optional<ListedVersion> newestUsableOlderWith(LocalDate date) {
        return versions.stream().filter(listed -> isUsableOlder(listed) && contains(listed, date)).max(BY_PUBLICATION);
    }

    private boolean isUsableOlder(ListedVersion listed) {
        return !listed.current() && listed.state() == ListedVersion.State.READY && !rejected.contains(listed.version());
    }

    private DayState stateWithoutUsableVersion(LocalDate date) {
        boolean listedSomewhere = versions.stream().anyMatch(listed -> contains(listed, date));
        return listedSomewhere ? DayState.NOT_LOADED : DayState.NOT_COVERED;
    }

    private static boolean contains(ListedVersion listed, LocalDate date) {
        return listed.days().containsKey(date);
    }

    private static LoadedDays.Day dayFrom(ListedVersion listed, LocalDate date) {
        DayState state = listed.days().get(date) > 0 ? DayState.WITH_TRIPS : DayState.WITHOUT_TRIPS;
        return LoadedDays.Day.loaded(state, listed.version());
    }
}
