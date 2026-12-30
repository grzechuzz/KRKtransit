package pl.krktransit.journeyplanner.application.port;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

public interface TimetableSource {
    List<ListedVersion> versions();

    VersionCatalog catalog(VersionId version);

    LineTrips lineTrips(VersionCatalog catalog, VersionCatalog.Line line, Map<String, Set<LocalDate>> serviceDays);
}
