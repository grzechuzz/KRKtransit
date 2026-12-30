package pl.krktransit.journeyplanner.domain.time;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Objects;

public record ServiceDay(LocalDate date) {
    public static final ZoneId ZONE = ZoneId.of("Europe/Warsaw");
    private static final Duration NOON_OFFSET = Duration.ofHours(12);

    public ServiceDay {
        Objects.requireNonNull(date, "date");
    }

    public static ServiceDay onLocalDateOf(Instant moment) {
        return new ServiceDay(LocalDate.ofInstant(moment, ZONE));
    }

    public Instant start() {
        return date.atTime(LocalTime.NOON).atZone(ZONE).toInstant().minus(NOON_OFFSET);
    }

    public Instant at(int secondsFromStart) {
        return start().plusSeconds(secondsFromStart);
    }
}
