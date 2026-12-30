package pl.krktransit.journeyplanner.domain.timetable;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.BUS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.TRAM;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import java.util.List;
import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class StopKeysTest {
    @Test
    void sharedCodeIsOneStandAcrossVersionsOfAFeedAndNeverAcrossFeeds() {
        Timetable timetable = new SyntheticTimetable().stop("old", "100-01").stop("second", "100-02")
                .stop("plain", "200").in(version(BUS, "next")).stop("new", "100-01")
                .in(version(TRAM, "current")).stop("tram", "100-01").build();

        StopKey bus = StopKey.shared(BUS, "100-01");
        StopKey tram = StopKey.shared(TRAM, "100-01");

        assertThat(timetable.stops()).filteredOn(stop -> !stop.stopId().equals("second") && !stop.stopId().equals("plain"))
                .extracting(timetable::keyOf).containsExactly(bus, bus, tram);
        assertThat(timetable.stopKeys()).containsExactly(bus, StopKey.shared(BUS, "100-02"),
                StopKey.shared(BUS, "200"), tram);
        assertThat(timetable.keysWithCode("100-01")).containsExactlyInAnyOrder(bus, tram);
        assertThat(timetable.keysInGroup("100"))
                .containsExactlyInAnyOrder(bus, StopKey.shared(BUS, "100-02"), tram);
        assertThat(timetable.keysInGroup("200")).containsExactly(StopKey.shared(BUS, "200"));
        assertThat(timetable.keysWithCode("999")).isEmpty();
    }

    @Test
    void emptyOrRepeatedCodeWorksOnlyWithinItsOwnVersion() {
        VersionId first = version(BUS, "current");
        VersionId next = version(BUS, "next");
        Timetable timetable = new SyntheticTimetable().stop("blank", "").stop("x", "7-1").stop("y", "7-1")
                .in(next).stop("blank", "").stop("x", "7-1").build();

        List<StopKey> keys = timetable.stops().stream().map(timetable::keyOf).toList();

        assertThat(keys).containsExactly(StopKey.local(first, "blank"), StopKey.local(first, "x"),
                StopKey.local(first, "y"), StopKey.local(next, "blank"), StopKey.shared(BUS, "7-1"));
        assertThat(timetable.keysWithCode("7-1")).containsExactlyInAnyOrder(StopKey.local(first, "x"),
                StopKey.local(first, "y"), StopKey.shared(BUS, "7-1"));
        assertThat(timetable.keysWithCode("")).isEmpty();
    }
}
