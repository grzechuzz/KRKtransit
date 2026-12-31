package pl.krktransit.journeyplanner.application.timetable;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;

public record ServiceWindow(LocalDate today) {
    private static final int DAYS_BACK = 1;
    private static final int DAYS_AHEAD = 13;

    public ServiceWindow {
        Objects.requireNonNull(today, "today");
    }

    public static ServiceWindow at(Instant moment) {
        return new ServiceWindow(ServiceDay.onLocalDateOf(moment).date());
    }

    public LocalDate first() {
        return today.minusDays(DAYS_BACK);
    }

    public LocalDate last() {
        return today.plusDays(DAYS_AHEAD);
    }

    public List<LocalDate> dates() {
        return first().datesUntil(last().plusDays(1)).toList();
    }

    boolean isFuture(LocalDate date) {
        return date.isAfter(today);
    }
}
