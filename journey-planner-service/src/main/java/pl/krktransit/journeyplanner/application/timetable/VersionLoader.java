package pl.krktransit.journeyplanner.application.timetable;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import pl.krktransit.journeyplanner.application.port.LineTrips;
import pl.krktransit.journeyplanner.application.port.TimetableSource;
import pl.krktransit.journeyplanner.application.port.VersionCatalog;
import pl.krktransit.journeyplanner.domain.timetable.Trip;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

record VersionLoader(TimetableSource source, TimetableLimits limits) {
    LoadedVersion load(VersionId version, Set<LocalDate> dates, Optional<LoadedVersion> known, TimetableSize beside) {
        LoadedVersion reused = known.orElseGet(() -> LoadedVersion.withoutTrips(source.catalog(version)))
                .onDates(dates);
        TimetableSize size = beside.plus(reused.size());
        requireRoom(version, size);
        Map<String, Set<LocalDate>> missing = reused.servicesMissingOn(dates);
        return missing.isEmpty() ? reused : extended(reused, missing, size);
    }

    private LoadedVersion extended(LoadedVersion reused, Map<String, Set<LocalDate>> missing, TimetableSize before) {
        Map<String, List<Trip>> fetched = new TreeMap<>();
        missing.keySet().forEach(serviceId -> fetched.put(serviceId, new ArrayList<>()));
        TimetableSize size = before;
        int skipped = 0;
        for (VersionCatalog.Line line : reused.catalog().lines()) {
            LineTrips reply = source.lineTrips(reused.catalog(), line, missing);
            size = size.plus(TimetableSize.of(reply.trips()));
            requireRoom(reused.id(), size);
            reply.tripsByService().forEach((serviceId, trips) -> fetched.get(serviceId).addAll(trips));
            skipped += reply.skippedTrips();
        }
        return reused.with(fetched, skipped);
    }

    private void requireRoom(VersionId version, TimetableSize size) {
        if (!limits.allow(size)) {
            throw new TimetableTooLarge(version, size);
        }
    }
}
