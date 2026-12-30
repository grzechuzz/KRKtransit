package pl.krktransit.journeyplanner.domain.timetable;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.OptionalInt;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class BoardingRuleTest {
    @ParameterizedTest
    @CsvSource(nullValues = "none", value = {
            "0, true, false", "1, false, false", "2, false, false", "3, true, true",
            "4, false, false", "-1, false, false", "none, false, false"})
    void gtfsTypeDecidesBoardingAndAlightingSeparately(Integer type, boolean allowed, boolean onRequest) {
        OptionalInt value = type == null ? OptionalInt.empty() : OptionalInt.of(type);
        StopVisit boarding = StopVisit.of(1, stop(), value, OptionalInt.of(1));
        StopVisit alighting = StopVisit.of(1, stop(), OptionalInt.of(1), value);

        assertThat(boarding.boarding().allowed()).isEqualTo(allowed);
        assertThat(boarding.boarding().onRequest()).isEqualTo(onRequest);
        assertThat(boarding.alighting()).isEqualTo(BoardingRule.FORBIDDEN);
        assertThat(alighting.alighting().allowed()).isEqualTo(allowed);
        assertThat(alighting.alighting().onRequest()).isEqualTo(onRequest);
        assertThat(alighting.boarding()).isEqualTo(BoardingRule.FORBIDDEN);
    }

    private static Stop stop() {
        return new SyntheticTimetable().stop("A").build().stops().getFirst();
    }
}
