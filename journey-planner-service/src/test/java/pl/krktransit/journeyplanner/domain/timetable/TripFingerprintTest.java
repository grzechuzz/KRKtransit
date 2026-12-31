package pl.krktransit.journeyplanner.domain.timetable;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.BUS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.DAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.TRAM;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.find;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import java.util.List;
import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;
import pl.krktransit.journeyplanner.support.SyntheticTimetable.Call;

class TripFingerprintTest {
    private static final ServiceDay SERVICE_DAY = new ServiceDay(DAY);
    private static final Call FIRST = call("A", "8:00");
    private static final Call LAST = call("B", "8:10");

    @Test
    void sameTripInAnotherVersionKeepsItsFingerprintWhateverElseANewVersionChanges() {
        String before = fingerprint(new SyntheticTimetable().trip("t-1", "124", FIRST, LAST), "t-1");

        SyntheticTimetable republished = new SyntheticTimetable().in(version(BUS, "next"))
                .stop("other-A", "A").stop("other-B", "B")
                .trip("t-999", "124", call("other-A", "8:00").sequence(5).alighting(BoardingRule.FORBIDDEN),
                        call("other-B", "8:10").sequence(9).boarding(BoardingRule.ON_REQUEST));

        assertThat(before).matches("[0-9a-f]{64}").isEqualTo(fingerprint(republished, "t-999"));
    }

    @Test
    void fingerprintChangesWithTheFeedDayLineStopsAndTimes() {
        String original = fingerprint(new SyntheticTimetable().trip("t", "124", FIRST, LAST), "t");
        Trip trip = find(new SyntheticTimetable().trip("t", "124", FIRST, LAST).build(), "t");

        assertThat(List.of(
                TripFingerprint.of(trip, new ServiceDay(DAY.plusDays(1))).value(),
                fingerprint(new SyntheticTimetable().in(version(TRAM, "current")).trip("t", "124", FIRST, LAST), "t"),
                fingerprint(new SyntheticTimetable().trip("t", "125", FIRST, LAST), "t"),
                fingerprint(new SyntheticTimetable().trip("t", "124", FIRST, call("C", "8:10")), "t"),
                fingerprint(new SyntheticTimetable().trip("t", "124", FIRST, LAST, call("C", "8:20")), "t"),
                fingerprint(new SyntheticTimetable().trip("t", "124", FIRST, call("B", "8:11")), "t"),
                fingerprint(new SyntheticTimetable().trip("t", "124", call("A", "7:59", "8:00"), LAST), "t"),
                fingerprint(new SyntheticTimetable().trip("t", "124", call("A", "8:00", "8:01"), LAST), "t")))
                .doesNotContain(original).doesNotHaveDuplicates();
    }

    @Test
    void fieldBoundariesAndTheKindOfStopMarkDoNotCollide() {
        String joinedOneWay = fingerprint(new SyntheticTimetable().stop("s", "B1").trip("t", "12", call("s", "8:00"), LAST), "t");
        String joinedOtherWay = fingerprint(new SyntheticTimetable().stop("s", "1B1").trip("t", "2", call("s", "8:00"), LAST), "t");
        String byCode = fingerprint(new SyntheticTimetable().stop("s", "X").trip("t", "12", call("s", "8:00"), LAST), "t");
        String byId = fingerprint(new SyntheticTimetable().stop("X", "").trip("t", "12", call("X", "8:00"), LAST), "t");

        assertThat(joinedOneWay).isNotEqualTo(joinedOtherWay);
        assertThat(byCode).isNotEqualTo(byId);
    }

    private static String fingerprint(SyntheticTimetable timetable, String tripId) {
        return TripFingerprint.of(find(timetable.build(), tripId), SERVICE_DAY).value();
    }
}
