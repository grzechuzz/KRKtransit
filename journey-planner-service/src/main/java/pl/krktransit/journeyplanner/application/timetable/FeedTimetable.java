package pl.krktransit.journeyplanner.application.timetable;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import pl.krktransit.journeyplanner.domain.timetable.Stop;
import pl.krktransit.journeyplanner.domain.timetable.Trip;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

public final class FeedTimetable {
    private final LoadedDays days;
    private final List<LoadedVersion> versions;

    FeedTimetable(LoadedDays days, List<LoadedVersion> versions) {
        this.days = Objects.requireNonNull(days, "days");
        this.versions = List.copyOf(versions);
        if (!days.versions().equals(this.versions.stream().map(LoadedVersion::id).toList())) {
            throw new IllegalArgumentException("feed timetable needs exactly the versions of its days");
        }
    }

    public LoadedDays days() {
        return days;
    }

    public List<Stop> stops() {
        return versions.stream().map(version -> version.catalog().stops().values()).flatMap(Collection::stream)
                .toList();
    }

    public List<Trip> trips() {
        return versions.stream().map(LoadedVersion::trips).flatMap(List::stream).toList();
    }

    public TimetableSize size() {
        return versions.stream().map(LoadedVersion::size).reduce(TimetableSize.NONE, TimetableSize::plus);
    }

    public int skippedTrips() {
        return versions.stream().mapToInt(LoadedVersion::skippedTrips).sum();
    }

    Optional<LoadedVersion> version(VersionId id) {
        return versions.stream().filter(version -> version.id().equals(id)).findFirst();
    }

    FeedTimetable reducedTo(LoadedDays remaining) {
        if (remaining.equals(days)) {
            return this;
        }
        return new FeedTimetable(remaining, remaining.versions().stream()
                .map(id -> version(id).orElseThrow().onDates(remaining.datesOf(id))).toList());
    }
}
