package pl.krktransit.journeyplanner.application.timetable;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.BUS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.application.port.SourceFailure;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.RecordedLog;

class RefreshFailureLogTest {
    private static final VersionId CURRENT = version(BUS, "current");
    private static final String DATA = " feed=" + BUS.name() + " hash=" + CURRENT.hash();

    @Test
    void refusedReadNamesItsTimetableDataAndCode() {
        var refused = SourceFailure.ofLine(SourceFailure.Kind.TEMPORARY, CURRENT, "route-111", "STORAGE_UNAVAILABLE");

        assertThat(logged(refused)).contains("stage=LOADING", "exception=" + SourceFailure.class.getName(),
                "read=LINE" + DATA + " route_id=route-111 code=STORAGE_UNAVAILABLE");
    }

    @Test
    void timetableOverTheLimitNamesItsVersionAndSize() {
        assertThat(logged(new TimetableTooLarge(CURRENT, new TimetableSize(12, 340))))
                .contains(DATA + " trips=12 stop_times=340");
    }

    @Test
    void anyOtherFailureIsLoggedWithoutItsMessage() {
        assertThat(logged(new IllegalStateException("characteristic message")))
                .contains("exception=java.lang.IllegalStateException at=" + RefreshFailureLogTest.class.getName())
                .doesNotContain("characteristic message");
    }

    private static String logged(RuntimeException failure) {
        try (var log = new RecordedLog()) {
            RefreshFailureLog.write(RefreshStage.LOADING, failure);
            return log.text();
        }
    }
}
