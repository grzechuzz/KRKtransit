package pl.krktransit.schedule.domain.schedule;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BoardingTypeTest {
    @Test
    void mapsKnownCodesAndTreatsOthersAsUnavailable() {
        for (int code = 0; code <= 3; code++) assertEquals(code, BoardingType.of(code).code());
        for (int code : new int[]{-1, 4, 99, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            assertEquals(1, BoardingType.of(code).code());
        }
    }
}
