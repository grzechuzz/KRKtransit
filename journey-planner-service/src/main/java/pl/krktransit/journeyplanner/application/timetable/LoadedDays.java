package pl.krktransit.journeyplanner.application.timetable;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

public record LoadedDays(VersionId current, NavigableMap<LocalDate, Day> days) {
    public record Day(DayState state, Optional<VersionId> version) {
        public Day {
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(version, "version");
            if (state.isLoaded() != version.isPresent()) {
                throw new IllegalArgumentException("exactly the loaded days have a version");
            }
        }

        static Day loaded(DayState state, VersionId version) {
            return new Day(state, Optional.of(version));
        }

        static Day missing(DayState state) {
            return new Day(state, Optional.empty());
        }
    }

    public LoadedDays {
        Objects.requireNonNull(current, "current");
        days = Collections.unmodifiableNavigableMap(new TreeMap<>(days));
    }

    public boolean isLoaded(LocalDate date) {
        return loadedDay(date).isPresent();
    }

    public NavigableSet<LocalDate> loadedDates() {
        return datesWhere(day -> day.state().isLoaded());
    }

    public NavigableSet<LocalDate> datesOf(VersionId version) {
        return datesWhere(day -> day.version().filter(version::equals).isPresent());
    }

    public List<VersionId> versions() {
        LinkedHashSet<VersionId> versions = new LinkedHashSet<>();
        versions.add(current);
        days.descendingMap().values().forEach(day -> day.version().ifPresent(versions::add));
        return List.copyOf(versions);
    }

    Optional<Day> loadedDay(LocalDate date) {
        return Optional.ofNullable(days.get(date)).filter(day -> day.state().isLoaded());
    }

    Optional<LoadedDays> keptOn(Collection<LocalDate> dates, Function<LocalDate, DayState> stateWhenMissing) {
        NavigableMap<LocalDate, Day> kept = new TreeMap<>();
        dates.forEach(date -> kept.put(date,
                loadedDay(date).orElseGet(() -> Day.missing(stateWhenMissing.apply(date)))));
        return Optional.of(new LoadedDays(current, kept)).filter(remaining -> !remaining.loadedDates().isEmpty());
    }

    private NavigableSet<LocalDate> datesWhere(Predicate<Day> condition) {
        NavigableSet<LocalDate> dates = new TreeSet<>();
        for (Map.Entry<LocalDate, Day> entry : days.entrySet()) {
            if (condition.test(entry.getValue())) {
                dates.add(entry.getKey());
            }
        }
        return Collections.unmodifiableNavigableSet(dates);
    }
}
