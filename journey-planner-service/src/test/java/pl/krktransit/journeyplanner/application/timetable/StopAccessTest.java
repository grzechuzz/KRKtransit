package pl.krktransit.journeyplanner.application.timetable;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.domain.timetable.BoardingRule.FORBIDDEN;
import static pl.krktransit.journeyplanner.domain.timetable.BoardingRule.ON_REQUEST;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;

import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class StopAccessTest {
    @Test
    void lastCallGivesNoBoardingFirstCallNoAlightingAndForbiddenCallsNeither() {
        Timetable timetable = new SyntheticTimetable().stop("UNUSED")
                .trip("only", "111", call("FIRST", "8:00"),
                        call("CLOSED", "8:05").boarding(FORBIDDEN).alighting(FORBIDDEN),
                        call("REQUEST", "8:07").boarding(ON_REQUEST).alighting(ON_REQUEST), call("LAST", "8:10"))
                .build();
        StopAccess access = StopAccess.of(timetable);

        assertThat(timetable.stopKeys()).filteredOn(access::boardingAllowed)
                .containsExactlyInAnyOrder(key(timetable, "FIRST"), key(timetable, "REQUEST"));
        assertThat(timetable.stopKeys()).filteredOn(access::alightingAllowed)
                .containsExactlyInAnyOrder(key(timetable, "REQUEST"), key(timetable, "LAST"));
    }

    private static StopKey key(Timetable timetable, String code) {
        return timetable.keysWithCode(code).iterator().next();
    }
}
