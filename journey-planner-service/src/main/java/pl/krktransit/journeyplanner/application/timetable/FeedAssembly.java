package pl.krktransit.journeyplanner.application.timetable;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import pl.krktransit.journeyplanner.application.port.SourceFailure;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

final class FeedAssembly {
    private final VersionLoader loader;
    private final RejectedVersions rejected;
    private final Optional<FeedTimetable> previous;
    private final Map<FeedId, LoadedDays> otherDays;
    private final TimetableSize others;
    private final Map<VersionId, LoadedVersion> loadedNow = new HashMap<>();
    private final List<RuntimeException> skippedOlder = new ArrayList<>();

    FeedAssembly(VersionLoader loader, RejectedVersions rejected, Optional<FeedTimetable> previous,
                 Map<FeedId, LoadedDays> otherDays, TimetableSize others) {
        this.loader = loader;
        this.rejected = rejected;
        this.previous = previous;
        this.otherDays = otherDays;
        this.others = others;
    }

    FeedOutcome load(LoadedDays target, Optional<FeedTimetable> fallback) {
        try {
            FeedTimetable loaded = withOlder(target, version(target, target.current(), others));
            return new FeedOutcome(Optional.of(loaded), Optional.empty(), skippedOlder);
        } catch (TimetableTooLarge failure) {
            rejected.rejectWithoutRoom(target.current(), target.current(), otherDays);
            return failed(fallback, failure);
        } catch (SourceFailure failure) {
            return afterRefusal(target.current(), fallback, failure);
        }
    }

    private FeedOutcome afterRefusal(VersionId current, Optional<FeedTimetable> fallback, SourceFailure failure) {
        return switch (failure.kind()) {
            case NO_CALENDAR -> failed(Optional.empty(), failure);
            case RESPONSE_TOO_LARGE -> {
                rejected.rejectForGood(current);
                yield failed(fallback, failure);
            }
            case TEMPORARY, VERSION_GONE, CONFIGURATION -> failed(fallback, failure);
        };
    }

    private FeedOutcome failed(Optional<FeedTimetable> remaining, RuntimeException failure) {
        return new FeedOutcome(remaining, Optional.of(failure), skippedOlder);
    }

    private FeedTimetable withOlder(LoadedDays target, LoadedVersion current) {
        List<LoadedVersion> loaded = new ArrayList<>(List.of(current));
        TimetableSize size = others.plus(current.size());
        for (VersionId older : target.versions().subList(1, target.versions().size())) {
            Optional<LoadedVersion> version = olderVersion(target, older, size);
            if (version.isEmpty()) {
                return withOlder(without(older, target), current);
            }
            loaded.add(version.get());
            size = size.plus(version.get().size());
        }
        return new FeedTimetable(target, loaded);
    }

    private Optional<LoadedVersion> olderVersion(LoadedDays target, VersionId older, TimetableSize beside) {
        try {
            return Optional.of(version(target, older, beside));
        } catch (TimetableTooLarge failure) {
            rejected.rejectWithoutRoom(older, target.current(), otherDays);
            skippedOlder.add(failure);
        } catch (SourceFailure failure) {
            requireUnusable(failure);
            rejected.rejectForGood(older);
            skippedOlder.add(failure);
        }
        return Optional.empty();
    }

    private static void requireUnusable(SourceFailure failure) {
        switch (failure.kind()) {
            case RESPONSE_TOO_LARGE, NO_CALENDAR -> { }
            case TEMPORARY, VERSION_GONE, CONFIGURATION -> throw failure;
        }
    }

    private LoadedVersion version(LoadedDays target, VersionId version, TimetableSize beside) {
        Optional<LoadedVersion> known = Optional.ofNullable(loadedNow.get(version))
                .or(() -> previous.flatMap(timetable -> timetable.version(version)));
        LoadedVersion loaded = loader.load(version, target.datesOf(version), known, beside);
        loadedNow.put(version, loaded);
        return loaded;
    }

    private LoadedDays without(VersionId older, LoadedDays target) {
        NavigableMap<LocalDate, LoadedDays.Day> days = new TreeMap<>(target.days());
        target.datesOf(older).forEach(date -> days.put(date, previousDay(date, older)));
        return new LoadedDays(target.current(), days);
    }

    private LoadedDays.Day previousDay(LocalDate date, VersionId unusable) {
        return previous.flatMap(timetable -> timetable.days().loadedDay(date))
                .filter(day -> !day.version().equals(Optional.of(unusable)))
                .orElseGet(() -> LoadedDays.Day.missing(DayState.NOT_LOADED));
    }
}
