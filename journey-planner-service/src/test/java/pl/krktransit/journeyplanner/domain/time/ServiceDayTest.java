package pl.krktransit.journeyplanner.domain.time;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ServiceDayTest {
    @ParameterizedTest
    @CsvSource({
            "2027-03-28, 01:30, 2027-03-28T00:30+01:00",
            "2027-03-27, 27:30, 2027-03-28T04:30+02:00",
            "2027-10-31, 01:30, 2027-10-31T02:30+02:00",
            "2027-10-30, 27:30, 2027-10-31T02:30+01:00",
            "2027-03-28, 04:00, 2027-03-28T04:00+02:00",
            "2027-10-31, 04:00, 2027-10-31T04:00+01:00"
    })
    void scheduleTimeIsCountedFromLocalNoonMinusTwelveHours(LocalDate date, String scheduleTime, OffsetDateTime expected) {
        assertThat(new ServiceDay(date).at(seconds(scheduleTime))).isEqualTo(expected.toInstant());
    }

    @ParameterizedTest
    @CsvSource({
            "2026-12-29T22:59:59Z, 2026-12-29",
            "2026-12-29T23:00:00Z, 2026-12-30",
            "2027-06-14T21:59:59Z, 2027-06-14",
            "2027-06-14T22:00:00Z, 2027-06-15"
    })
    void localDayChangesAtWarsawMidnight(Instant moment, LocalDate expected) {
        assertThat(ServiceDay.onLocalDateOf(moment)).isEqualTo(new ServiceDay(expected));
    }

    @Test
    void ordinaryDayStartsAtLocalMidnight() {
        LocalDate date = LocalDate.of(2026, 12, 29);

        assertThat(new ServiceDay(date).start()).isEqualTo(date.atTime(LocalTime.MIDNIGHT).atZone(ServiceDay.ZONE).toInstant());
    }

    private static int seconds(String scheduleTime) {
        String[] parts = scheduleTime.split(":");
        return Integer.parseInt(parts[0]) * 3600 + Integer.parseInt(parts[1]) * 60;
    }
}
