package pl.krktransit.journeyplanner.adapter.outbound.schedule;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import pl.krktransit.journeyplanner.application.port.VersionCatalog;
import pl.krktransit.journeyplanner.domain.timetable.GeoPoint;
import pl.krktransit.journeyplanner.domain.timetable.Stop;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.schedule.contracts.v1.CatalogService;
import pl.krktransit.schedule.contracts.v1.CatalogStop;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogResponse;

final class CatalogMapper {
    private static final double LATITUDE_LIMIT = 90;
    private static final double LONGITUDE_LIMIT = 180;

    VersionCatalog map(GetScheduleCatalogResponse response, VersionId version) {
        var lines = response.getLinesList().stream()
                .map(line -> new VersionCatalog.Line(line.getRouteId(), line.getLineNumber())).toList();
        Map<String, Stop> stops = new LinkedHashMap<>();
        response.getStopsList().forEach(stop -> stops.put(stop.getStopId(), stop(version, stop)));
        Map<String, Set<LocalDate>> services = new LinkedHashMap<>();
        response.getServicesList().forEach(service -> services.put(service.getServiceId(), dates(service)));
        return new VersionCatalog(version, lines, stops, services);
    }

    private static Set<LocalDate> dates(CatalogService service) {
        return service.getDatesList().stream().map(LocalDate::parse).collect(Collectors.toUnmodifiableSet());
    }

    private static Stop stop(VersionId version, CatalogStop source) {
        return new Stop(version, source.getStopId(), Optional.of(source.getStopCode()), source.getStopName(),
                Optional.of(source.getStopDesc()), point(source));
    }

    private static Optional<GeoPoint> point(CatalogStop source) {
        boolean usable = source.hasLatitude() && source.hasLongitude()
                && within(source.getLatitude(), LATITUDE_LIMIT) && within(source.getLongitude(), LONGITUDE_LIMIT);
        return usable ? Optional.of(new GeoPoint(source.getLatitude(), source.getLongitude())) : Optional.empty();
    }

    private static boolean within(double value, double limit) {
        return Math.abs(value) <= limit;
    }
}
