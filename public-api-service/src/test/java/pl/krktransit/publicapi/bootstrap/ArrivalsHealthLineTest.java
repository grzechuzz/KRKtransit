package pl.krktransit.publicapi.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import pl.krktransit.publicapi.application.upcoming.ArrivalTally;

class ArrivalsHealthLineTest {
    @Test
    void reportsArrivalRowsBySource() {
        assertThat(ArrivalsHealthLine.format(new ArrivalTally.Counts(40, 2, 15, 1))).containsExactly(
                "event=arrivals_health ml_1m=40 ml_missing_1m=2 operator_1m=15 operator_missing_1m=1");
    }
}
