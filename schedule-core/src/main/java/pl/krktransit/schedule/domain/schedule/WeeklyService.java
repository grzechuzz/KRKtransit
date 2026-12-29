package pl.krktransit.schedule.domain.schedule;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Set;

public record WeeklyService(String serviceId, Set<DayOfWeek> days, LocalDate startDate, LocalDate endDate) {
    private static final int MAX_SERVICE_ID_LENGTH = 500;

    public WeeklyService {
        requireServiceId(serviceId);
        days = Set.copyOf(days);
        Objects.requireNonNull(startDate, "startDate");
        Objects.requireNonNull(endDate, "endDate");
        if (endDate.isBefore(startDate)) throw new IllegalArgumentException("end date precedes start date");
    }

    boolean runsOn(LocalDate date) {
        return !date.isBefore(startDate) && !date.isAfter(endDate) && days.contains(date.getDayOfWeek());
    }

    static void requireServiceId(String serviceId) {
        if (serviceId == null || serviceId.isBlank() || serviceId.indexOf('\0') >= 0
                || serviceId.codePointCount(0, serviceId.length()) > MAX_SERVICE_ID_LENGTH) {
            throw new IllegalArgumentException("service id is blank, too long or contains NUL");
        }
    }
}
