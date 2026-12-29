package pl.krktransit.schedule.domain.schedule;

import java.time.LocalDate;
import java.util.Objects;

public record ServiceDateException(String serviceId, LocalDate date, Type type) {
    public enum Type { ADDED, REMOVED }

    public ServiceDateException {
        WeeklyService.requireServiceId(serviceId);
        Objects.requireNonNull(date, "date");
        Objects.requireNonNull(type, "type");
    }
}
