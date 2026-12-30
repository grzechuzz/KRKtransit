package pl.krktransit.journeyplanner.application.timetable;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import pl.krktransit.journeyplanner.application.port.VersionCatalog;
import pl.krktransit.journeyplanner.domain.timetable.Trip;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

record LoadedVersion(VersionCatalog catalog, Map<String, List<Trip>> tripsByService, int skippedTrips) {
    LoadedVersion {
        Map<String, List<Trip>> copied = new TreeMap<>();
        tripsByService.forEach((serviceId, trips) -> copied.put(serviceId, List.copyOf(trips)));
        tripsByService = Collections.unmodifiableMap(copied);
    }

    static LoadedVersion withoutTrips(VersionCatalog catalog) {
        return new LoadedVersion(catalog, Map.of(), 0);
    }

    VersionId id() {
        return catalog.version();
    }

    List<Trip> trips() {
        return tripsByService.values().stream().flatMap(List::stream).toList();
    }

    TimetableSize size() {
        return TimetableSize.of(trips());
    }

    LoadedVersion onDates(Set<LocalDate> dates) {
        Map<String, List<Trip>> kept = new TreeMap<>();
        servicesOn(dates).forEach((serviceId, days) -> {
            if (tripsByService.containsKey(serviceId)) {
                kept.put(serviceId, tripsByService.get(serviceId).stream().map(trip -> trip.onDays(days)).toList());
            }
        });
        return new LoadedVersion(catalog, kept, skippedTrips);
    }

    Map<String, Set<LocalDate>> servicesMissingOn(Set<LocalDate> dates) {
        Map<String, Set<LocalDate>> missing = servicesOn(dates);
        missing.keySet().removeAll(tripsByService.keySet());
        return missing;
    }

    LoadedVersion with(Map<String, List<Trip>> fetched, int skipped) {
        Map<String, List<Trip>> extended = new TreeMap<>(tripsByService);
        extended.putAll(fetched);
        return new LoadedVersion(catalog, extended, skippedTrips + skipped);
    }

    private Map<String, Set<LocalDate>> servicesOn(Set<LocalDate> dates) {
        Map<String, Set<LocalDate>> services = new TreeMap<>();
        catalog.services().forEach((serviceId, days) -> {
            Set<LocalDate> running = days.stream().filter(dates::contains).collect(Collectors.toUnmodifiableSet());
            if (!running.isEmpty()) {
                services.put(serviceId, running);
            }
        });
        return services;
    }
}
