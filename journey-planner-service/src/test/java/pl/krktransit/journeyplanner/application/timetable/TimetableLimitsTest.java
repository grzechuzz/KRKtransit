package pl.krktransit.journeyplanner.application.timetable;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.BUS;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.MOBILIS;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.TODAY;
import static pl.krktransit.journeyplanner.application.timetable.LoadingCycle.TRAM;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import io.grpc.Status;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

class TimetableLimitsTest {
    private static final int NO_CALL_LIMIT = 1_000_000;
    private static final VersionId OLDER = version(BUS, "older");
    private static final VersionId REPLACED = version(BUS, "replaced");
    private static final VersionId CURRENT = version(BUS, "current");
    private static final VersionId SUBURBAN = version(MOBILIS, "suburban");
    private static final VersionId TRAMS = version(TRAM, "trams");
    private static final VersionId FEWER_TRAMS = version(TRAM, "fewer-trams");

    @ParameterizedTest
    @CsvSource({"45,1000000", "1000000,90"})
    void ordinaryPublicationDoesNotCountTheSetItReplaces(int trips, int stopTimes) {
        try (LoadingCycle cycle = new LoadingCycle(new TimetableLimits(trips, stopTimes))) {
            cycle.publish(OLDER, -1, 13, "111", "304");
            cycle.publish(SUBURBAN, -1, 13, "201");
            cycle.run();
            cycle.publish(CURRENT, -1, 13, "111", "304");

            Map<FeedId, FeedOutcome> outcomes = cycle.run();

            assertThat(outcomes.get(BUS).failure()).isEmpty();
            assertThat(cycle.working(BUS).days().versions()).containsExactly(CURRENT);
        }
    }

    @Test
    void downloadStopsAtTheLineOverTheSharedLimitAndIsRetriedOnlyAfterAnotherFeedChanges() {
        try (LoadingCycle cycle = new LoadingCycle(new TimetableLimits(75, NO_CALL_LIMIT))) {
            cycle.publish(OLDER, -1, 13, "111");
            cycle.publish(TRAMS, -1, 13, "1", "4", "8");
            cycle.run();
            cycle.publish(CURRENT, -1, 13, "111", "164", "304", "578");

            Map<FeedId, FeedOutcome> outcomes = cycle.run();

            assertThat(cycle.lineReads(CURRENT)).hasSize(3);
            assertThat(outcomes.get(BUS).failure()).containsInstanceOf(TimetableTooLarge.class);
            assertThat(cycle.working(BUS).days().versions()).containsExactly(OLDER);

            cycle.run();
            assertThat(cycle.reads(CURRENT)).isEmpty();

            cycle.publish(FEWER_TRAMS, -1, 13, "1");
            cycle.run();
            cycle.run();
            assertThat(cycle.working(BUS).days().versions()).containsExactly(CURRENT);
        }
    }

    @ParameterizedTest
    @CsvSource({"26,", "1000,RESPONSE_TOO_LARGE", "1000,CALENDAR_UNAVAILABLE"})
    void unusableOlderVersionNeverKeepsTheCurrentOneOut(int trips, String refusal) {
        try (LoadingCycle cycle = new LoadingCycle(new TimetableLimits(trips, NO_CALL_LIMIT))) {
            cycle.publish(OLDER, -1, 13, "111");
            cycle.publish(CURRENT, 1, 13, "111", "304");
            if (refusal != null) {
                cycle.schedule.fail(request -> request.hash().equals(OLDER.hash()), Status.FAILED_PRECONDITION,
                        refusal);
            }

            FeedOutcome outcome = cycle.run().get(BUS);

            assertThat(outcome.failure()).isEmpty();
            assertThat(outcome.skippedOlder()).hasSize(1);
            assertThat(cycle.working(BUS).trips()).hasSize(26).allMatch(trip -> trip.version().equals(CURRENT));
            assertThat(cycle.working(BUS).days().days().get(TODAY).state()).isEqualTo(DayState.NOT_LOADED);
            LoadedDays loaded = cycle.working(BUS).days();
            cycle.run();
            assertThat(cycle.reads(OLDER)).isEmpty();
            assertThat(cycle.reads(CURRENT)).isEmpty();
            assertThat(cycle.working(BUS).days()).isEqualTo(loaded);
        }
    }

    @Test
    void olderVersionWithoutRoomIsRetriedAfterTheCurrentVersionOfItsFeedChanges() {
        try (LoadingCycle cycle = new LoadingCycle(new TimetableLimits(27, NO_CALL_LIMIT))) {
            cycle.publish(OLDER, -1, 13, "111");
            cycle.publish(REPLACED, 1, 13, "111", "304");
            cycle.run();
            assertThat(cycle.working(BUS).days().versions()).containsExactly(REPLACED);
            cycle.publish(CURRENT, 1, 13, "111");

            cycle.run();

            assertThat(cycle.working(BUS).days().versions()).containsExactly(CURRENT, OLDER);
        }
    }

    @Test
    void reusedOlderDaysMakeRoomForTheCurrentVersion() {
        try (LoadingCycle cycle = new LoadingCycle(new TimetableLimits(26, NO_CALL_LIMIT))) {
            cycle.publish(OLDER, -1, 13, "111");
            cycle.run();
            cycle.publish(CURRENT, 1, 13, "111", "304");
            cycle.schedule.remove(OLDER);

            cycle.run();

            assertThat(cycle.workingTrips(BUS)).hasSize(26).contains("trip-304-13");
            assertThat(cycle.working(BUS).days().versions()).containsExactly(CURRENT);
        }
    }

    @Test
    void dayAlreadyLoadedSurvivesWhenItsNewerSourceTurnsOutUnusable() {
        try (LoadingCycle cycle = new LoadingCycle(TimetableLimits.STANDARD)) {
            cycle.publish(OLDER, -1, 13, "111");
            cycle.run();
            cycle.publish(REPLACED, -1, 13, "111");
            cycle.publish(CURRENT, 1, 13, "111");
            cycle.schedule.fail(request -> request.hash().equals(REPLACED.hash()), Status.RESOURCE_EXHAUSTED,
                    "RESPONSE_TOO_LARGE");

            cycle.run();

            assertThat(cycle.working(BUS).days().versions()).containsExactly(CURRENT, OLDER);
            assertThat(cycle.working(BUS).days().datesOf(OLDER)).containsExactly(TODAY.minusDays(1), TODAY);
            assertThat(cycle.reads(OLDER)).isEmpty();
        }
    }
}
