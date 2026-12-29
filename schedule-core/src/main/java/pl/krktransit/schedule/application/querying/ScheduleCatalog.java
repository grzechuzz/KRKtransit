package pl.krktransit.schedule.application.querying;

import java.time.LocalDate;
import java.util.List;
import pl.krktransit.schedule.domain.schedule.Route;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;
import pl.krktransit.schedule.domain.schedule.Stop;

public record ScheduleCatalog(ScheduleHash hash, List<Route> lines, List<Stop> stops, List<Service> services) {
    public ScheduleCatalog {
        lines = List.copyOf(lines);
        stops = List.copyOf(stops);
        services = List.copyOf(services);
    }

    public record Service(String id, List<LocalDate> dates) {
        public Service { dates = List.copyOf(dates); }
    }
}
