package pl.krktransit.journeyplanner.application.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;
import static pl.krktransit.journeyplanner.application.search.Notice.Type.CARRIER_NOT_COVERED;
import static pl.krktransit.journeyplanner.application.search.Notice.Type.CARRIER_TIMETABLE_UNAVAILABLE;
import static pl.krktransit.journeyplanner.application.search.Notice.Type.CARRIER_WITHOUT_TRIPS;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.BUS_VERSION;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.MOBILIS_VERSION;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.TRAM_VERSION;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.at;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.days;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.request;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.timetable;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.trips;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.window;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.ARRIVE_BY;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.DEPART_AT;
import static pl.krktransit.journeyplanner.domain.timetable.BoardingRule.FORBIDDEN;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.BUS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.DAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.MOBILIS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.TRAM;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import io.grpc.Status;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import pl.krktransit.journeyplanner.application.search.SearchEndpoint.Point;
import pl.krktransit.journeyplanner.application.search.SearchEndpoint.StopCode;
import pl.krktransit.journeyplanner.application.search.SearchEndpoint.StopGroup;
import pl.krktransit.journeyplanner.domain.ranking.Preference;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.GeoPoint;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;
import pl.krktransit.schedule.contracts.v1.CalendarIssue;

class JourneySearchTest {
    private static final Point POINT = new Point(new GeoPoint(50.06, 19.94));
    private static final StopCode UNKNOWN = new StopCode("NOWHERE");
    private static final StopCode IDLE = new StopCode("IDLE");
    private static final StopCode A = new StopCode("A");
    private static final StopCode B = new StopCode("B");
    private static final Instant NOON = at("12:00");
    private static final Instant YESTERDAY = at(DAY.minusDays(1), "12:00");
    private static final Instant AFTER_THE_WINDOW = at(DAY.plusDays(14), "12:00");

    private final SearchedPlanner planner = new SearchedPlanner();

    @AfterEach
    void stop() {
        planner.close();
    }

    @ParameterizedTest
    @MethodSource("checksInOrder")
    void firstMetConditionDecidesTheStatus(Consumer<SearchedPlanner> situation, SearchEndpoint origin,
                                           SearchEndpoint destination, Instant time, SearchStatus status) {
        situation.accept(planner);

        SearchResult result = planner.search(request(DEPART_AT, origin, destination, time));

        assertThat(result.status()).isEqualTo(status);
        assertThat(result.cards().isEmpty()).isEqualTo(status != SearchStatus.OK);
        assertThat(result.snapshotTime().isPresent()).isEqualTo(planner.current.snapshot().isPresent());
    }

    static Stream<Arguments> checksInOrder() {
        Consumer<SearchedPlanner> nothingLoaded = planner -> { };
        Consumer<SearchedPlanner> disconnected = planner -> planner.disconnected = true;
        Consumer<SearchedPlanner> working = planner -> planner.publishAll().refresh();
        Consumer<SearchedPlanner> withoutTram = planner -> planner.publishBus().publishMobilis().refresh();
        Consumer<SearchedPlanner> withAGap = planner -> planner.publish(BUS_VERSION, timetable(BUS_VERSION,
                DAY, DAY.plusDays(2)).trip("direct", "1", call("A", "13:05"), call("B", "13:25"))).refresh();
        return Stream.of(
                argumentSet("budget before a missing timetable", disconnected, POINT, UNKNOWN, YESTERDAY,
                        SearchStatus.SEARCH_LIMIT_REACHED),
                argumentSet("missing timetable before a point", nothingLoaded, POINT, UNKNOWN, YESTERDAY,
                        SearchStatus.TIMETABLE_UNAVAILABLE),
                argumentSet("no working carrier", (Consumer<SearchedPlanner>) JourneySearchTest::loseEveryCalendar,
                        POINT, B, NOON, SearchStatus.TIMETABLE_UNAVAILABLE),
                argumentSet("no loaded day from today on", (Consumer<SearchedPlanner>) JourneySearchTest::expire,
                        A, B, AFTER_THE_WINDOW, SearchStatus.TIMETABLE_UNAVAILABLE),
                argumentSet("point as origin before the date", working, POINT, UNKNOWN, YESTERDAY,
                        SearchStatus.NO_WALKING_ACCESS),
                argumentSet("point as destination", working, A, POINT, NOON, SearchStatus.NO_WALKING_ACCESS),
                argumentSet("yesterday before an unknown stop", working, UNKNOWN, B, YESTERDAY,
                        SearchStatus.DATE_OUT_OF_RANGE),
                argumentSet("day after the window", working, UNKNOWN, B, AFTER_THE_WINDOW,
                        SearchStatus.DATE_OUT_OF_RANGE),
                argumentSet("day no carrier covers", withAGap, A, B, at(DAY.plusDays(1), "12:00"),
                        SearchStatus.DATE_OUT_OF_RANGE),
                argumentSet("unknown stop without one carrier", withoutTram, UNKNOWN, IDLE, NOON,
                        SearchStatus.NO_CONNECTION_IN_RANGE),
                argumentSet("stop without trips", working, IDLE, B, NOON, SearchStatus.STOP_NOT_SERVED),
                argumentSet("nothing in the range", working, A, B, at("8:00"), SearchStatus.NO_CONNECTION_IN_RANGE),
                argumentSet("journey found", working, A, B, NOON, SearchStatus.OK));
    }

    @Test
    void unknownStopAndCommonStandAreRejectedInThatOrder() {
        planner.publish(BUS_VERSION, timetable(BUS_VERSION, window()).stop("a1", "10-01").stop("a2", "10-02")
                .trip("loop", "1", call("a1", "13:05"), call("a2", "13:25"))).publishMobilis().publishTram().refresh();

        assertRejected(UNKNOWN, UNKNOWN, SearchRejected.Reason.UNKNOWN_STOP);
        assertRejected(new StopGroup("10"), UNKNOWN, SearchRejected.Reason.UNKNOWN_STOP);
        assertRejected(new StopGroup("10"), new StopCode("10-02"), SearchRejected.Reason.SAME_ORIGIN_AND_DESTINATION);
        assertThat(trips(planner.search(request(DEPART_AT, "10-01", "10-02", NOON)))).containsExactly("loop");
    }

    @ParameterizedTest
    @CsvSource({
            "IDLE, B, STOP_NOT_SERVED", "A, IDLE, STOP_NOT_SERVED", "EXIT, B, STOP_NOT_SERVED",
            "A, ENTRY, STOP_NOT_SERVED", "B, A, STOP_NOT_SERVED", "EXIT-GROUP, B, OK"})
    void placeWithoutBoardingOrAlightingIsNotServedOnlyWhenEveryCarrierWorks(String origin, String destination,
                                                                             SearchStatus status) {
        planner.publish(BUS_VERSION, timetable(BUS_VERSION, window()).stop("IDLE").stop("EXIT", "EXIT-1")
                .stop("OTHER", "EXIT-2").trip("direct", "1", call("A", "13:05"),
                        call("EXIT", "13:10").boarding(FORBIDDEN), call("ENTRY", "13:15").alighting(FORBIDDEN),
                        call("B", "13:25"))
                .trip("other", "2", call("OTHER", "13:30"), call("B", "13:40"))).publishMobilis();
        planner.refresh();
        SearchEndpoint start = switch (origin) {
            case "EXIT" -> new StopCode("EXIT-1");
            case "EXIT-GROUP" -> new StopGroup("EXIT");
            default -> new StopCode(origin);
        };
        SearchRequest request = request(DEPART_AT, start, new StopCode(destination), NOON);

        assertThat(planner.search(request).status()).isEqualTo(status == SearchStatus.OK
                ? SearchStatus.OK : SearchStatus.NO_CONNECTION_IN_RANGE);

        planner.publishTram().refresh();
        assertThat(planner.search(request).status()).isEqualTo(status);
    }

    @Test
    void unavailableCarrierIsNamedInEveryResponse() {
        assertThat(planner.search(request(DEPART_AT, A, B, at("23:00"))).notices()).containsExactly(
                unavailable(BUS, DAY), unavailable(BUS, DAY.plusDays(1)),
                unavailable(MOBILIS, DAY), unavailable(MOBILIS, DAY.plusDays(1)),
                unavailable(TRAM, DAY), unavailable(TRAM, DAY.plusDays(1)));
        planner.publishBus().publishTram().refresh();

        SearchResult found = planner.search(request(DEPART_AT, A, B, NOON));
        assertThat(found.status()).isEqualTo(SearchStatus.OK);
        assertThat(trips(found)).containsExactly("direct");
        assertThat(found.notices()).containsExactly(unavailable(MOBILIS, DAY));
        assertThat(planner.search(request(DEPART_AT, POINT, B, NOON)).notices())
                .containsExactly(unavailable(MOBILIS, DAY));
        assertThat(planner.search(request(DEPART_AT, UNKNOWN, B, NOON)).notices())
                .containsExactly(unavailable(MOBILIS, DAY));
        assertThat(planner.search(request(DEPART_AT, A, B, AFTER_THE_WINDOW)).notices())
                .containsExactly(unavailable(MOBILIS, DAY.plusDays(14)));
        planner.disconnected = true;
        assertThat(planner.search(request(DEPART_AT, A, B, NOON)).notices())
                .containsExactly(unavailable(MOBILIS, DAY));
    }

    @Test
    void carrierWithoutACalendarAndCarrierWithAnUnreadyVersionAreNamedAsUnavailable() {
        planner.publishAll();
        planner.schedule.noCalendar(MOBILIS_VERSION, CalendarIssue.CALENDAR_ISSUE_TOO_MANY_SERVICE_DAYS)
                .notReady(TRAM_VERSION);

        SearchResult result = planner.refresh().search(request(DEPART_AT, A, B, NOON));

        assertThat(result.status()).isEqualTo(SearchStatus.OK);
        assertThat(result.notices()).containsExactly(unavailable(MOBILIS, DAY), unavailable(TRAM, DAY));
    }

    @Test
    void dayNoticesCoverTheTouchedDaysOfTheWindowFromTheDateCheckOn() {
        planner.publish(MOBILIS_VERSION, timetable(MOBILIS_VERSION, days(-1, 5))
                .trip("mobilis", "304", call("M1", "13:00"), call("M2", "13:30")));
        planner.schedule.calendar(MOBILIS_VERSION, DAY.plusDays(6));
        planner.publishBus().publishTram().refresh();
        LocalDate empty = DAY.plusDays(6);
        LocalDate uncovered = DAY.plusDays(7);
        Notice withoutTrips = new Notice(CARRIER_WITHOUT_TRIPS, MOBILIS, empty);
        Notice notCovered = new Notice(CARRIER_NOT_COVERED, MOBILIS, uncovered);

        assertThat(planner.search(request(DEPART_AT, A, B, at(empty, "22:00"))).notices())
                .containsExactly(withoutTrips);
        assertThat(planner.search(request(DEPART_AT, A, B, at(empty, "22:01"))).notices())
                .containsExactly(withoutTrips, notCovered);
        assertThat(planner.search(request(ARRIVE_BY, A, B, at(uncovered, "2:00"))).notices())
                .containsExactly(notCovered);
        assertThat(planner.search(request(ARRIVE_BY, A, B, at(uncovered, "1:59"))).notices())
                .containsExactly(withoutTrips, notCovered);
        assertThat(planner.search(request(DEPART_AT, IDLE, B, at(empty, "12:00"))).notices())
                .containsExactly(withoutTrips);
        assertThat(planner.search(request(DEPART_AT, POINT, B, at(empty, "12:00"))).notices()).isEmpty();
        assertThat(planner.search(request(DEPART_AT, A, B, at(DAY.plusDays(13), "23:00"))).notices())
                .containsExactly(new Notice(CARRIER_NOT_COVERED, MOBILIS, DAY.plusDays(13)));
    }

    @Test
    void dayInTheCalendarThatWasNotLoadedCountsAsAnUnavailableTimetable() {
        LocalDate newDay = DAY.plusDays(14);
        planner.publish(BUS_VERSION, timetable(BUS_VERSION, days(-1, 14))
                        .trip("direct", "1", call("A", "13:05"), call("B", "13:25")))
                .publish(MOBILIS_VERSION, timetable(MOBILIS_VERSION, window())
                        .trip("mobilis", "304", call("M1", "13:00"), call("M2", "13:30"))
                        .on(newDay).trip("new", "304", call("M1", "13:00"), call("M2", "13:30")))
                .publishTram().refresh();
        planner.clock.advance(Duration.ofDays(1));
        planner.schedule.fail(read -> read.feed().equals(MOBILIS.name()), Status.UNAVAILABLE, null);
        planner.refresh();

        SearchResult result = planner.search(request(DEPART_AT, A, B, at(newDay, "12:00")));

        assertThat(result.status()).isEqualTo(SearchStatus.OK);
        assertThat(result.notices()).containsExactly(unavailable(MOBILIS, newDay),
                new Notice(CARRIER_NOT_COVERED, TRAM, newDay));
    }

    @Test
    void nightTripOfYesterdayIsFoundAtHalfPastThreeOnAHoliday() {
        planner.publish(BUS_VERSION, timetable(BUS_VERSION, DAY.minusDays(1))
                .trip("night", "601", call("A", "27:35"), call("B", "27:50")));
        planner.schedule.calendar(BUS_VERSION, DAY);
        planner.publishMobilis().publishTram().refresh();

        SearchResult result = planner.search(request(DEPART_AT, A, B, at("3:30")));

        assertThat(trips(result)).containsExactly("night");
        assertThat(result.cards().getFirst().journey().departure()).isEqualTo(at("3:35"));
        assertThat(result.notices()).containsExactly(new Notice(CARRIER_WITHOUT_TRIPS, BUS, DAY));
    }

    @ParameterizedTest
    @CsvSource({"NOWHERE, B", "A, NOWHERE", "IDLE, B"})
    void stopIsNotDeniedWhileTheTimetableOfTheRequestedDayIsMissing(String origin, String destination) {
        publishBusesWithoutTheOlderVersion(call("A", "13:05"), call("B", "13:25"));

        SearchResult today = planner.search(request(DEPART_AT, origin, destination, NOON));

        assertThat(today.status()).isEqualTo(SearchStatus.NO_CONNECTION_IN_RANGE);
        assertThat(today.notices()).containsExactly(unavailable(BUS, DAY));
    }

    @Test
    void completeDayStillDeniesAnUnknownOrIdleStop() {
        publishBusesWithoutTheOlderVersion(call("A", "13:05"), call("B", "13:25"));
        Instant tomorrow = at(DAY.plusDays(1), "12:00");

        assertThatThrownBy(() -> planner.search(request(DEPART_AT, UNKNOWN, B, tomorrow)))
                .isInstanceOf(SearchRejected.class);
        assertThat(planner.search(request(DEPART_AT, IDLE, B, tomorrow)).status())
                .isEqualTo(SearchStatus.STOP_NOT_SERVED);
    }

    @ParameterizedTest
    @CsvSource({"DEPART_AT, 3:30, true", "DEPART_AT, 5:59, true", "DEPART_AT, 6:00, false",
            "ARRIVE_BY, 7:59, true", "ARRIVE_BY, 8:00, false"})
    void missingTimetableOfYesterdayIsNamedOnlyForANightRange(SearchMode mode, String time, boolean named) {
        publishBusesWithoutTheOlderVersion(call("A", "27:35"), call("B", "27:50"));
        LocalDate tomorrow = DAY.plusDays(1);

        SearchResult result = planner.search(request(mode, A, B, at(tomorrow, time)));

        assertThat(result.notices()).isEqualTo(named ? List.of(unavailable(BUS, DAY)) : List.of());
        assertThat(result.incompleteRange()).isFalse();
    }

    @Test
    void replacedTimetableDoesNotAffectARunningSearch() {
        VersionId next = version(BUS, "next");
        planner.publish(BUS_VERSION, timetable(BUS_VERSION, window())
                .trip("first", "1", call("A", "13:05"), call("C", "13:10"))
                .trip("second", "2", call("C", "13:15"), call("B", "13:25"))).publishMobilis().publishTram().refresh();
        Instant builtAt = planner.current.snapshot().orElseThrow().builtAt();
        planner.publish(next, timetable(next, window()).trip("replaced", "1", call("A", "13:05"), call("B", "13:06")));
        planner.afterSlice = () -> {
            if (planner.slices.size() == 1) {
                planner.clock.advance(Duration.ofMillis(1));
                planner.refresh();
            }
        };

        SearchResult running = planner.search(request(DEPART_AT, A, B, NOON));

        assertThat(trips(running)).containsExactly("first+second");
        assertThat(running.snapshotTime()).contains(builtAt);
        assertThat(trips(planner.search(request(DEPART_AT, A, B, NOON)))).containsExactly("replaced");
        assertThat(planner.current.snapshot().orElseThrow().builtAt()).isAfter(builtAt);
    }

    @Test
    void journeyOverFourHoursOrTheRequestedTransfersIsNotProposed() {
        planner.publish(BUS_VERSION, timetable(BUS_VERSION, window())
                .trip("first", "1", call("A", "13:05"), call("C", "13:10"))
                .trip("second", "2", call("C", "13:15"), call("B", "13:25"))
                .trip("four", "3", call("A", "13:20"), call("D", "17:20"))
                .trip("longer", "4", call("A", "13:20"), call("E", "17:20:01"))).publishMobilis().publishTram()
                .refresh();
        SearchRequest direct = new SearchRequest(A, B, NOON, DEPART_AT, 0, Preference.FASTEST);

        assertThat(trips(planner.search(request(DEPART_AT, "A", "D", NOON)))).containsExactly("four");
        assertThat(planner.search(request(DEPART_AT, "A", "E", NOON)).status())
                .isEqualTo(SearchStatus.NO_CONNECTION_IN_RANGE);
        assertThat(planner.search(direct).status()).isEqualTo(SearchStatus.NO_CONNECTION_IN_RANGE);
        assertThat(trips(planner.search(request(DEPART_AT, A, B, NOON)))).containsExactly("first+second");
    }

    private void publishBusesWithoutTheOlderVersion(SyntheticTimetable.Call... calls) {
        VersionId older = version(BUS, "older");
        planner.publish(older, timetable(older, days(-1, 0)).trip("older", "601", calls))
                .publish(BUS_VERSION, timetable(BUS_VERSION, days(1, 13)).stop("IDLE").trip("newer", "601", calls))
                .publishMobilis().publishTram();
        planner.schedule.fail(read -> read.hash().equals(older.hash()), Status.RESOURCE_EXHAUSTED,
                "RESPONSE_TOO_LARGE");
        planner.refresh();
    }

    private void assertRejected(SearchEndpoint origin, SearchEndpoint destination, SearchRejected.Reason reason) {
        assertThatThrownBy(() -> planner.search(request(DEPART_AT, origin, destination, NOON)))
                .isInstanceOfSatisfying(SearchRejected.class,
                        rejected -> assertThat(rejected.reason()).isEqualTo(reason))
                .hasMessageNotContaining("NOWHERE").hasMessageNotContaining("10-02");
    }

    private static Notice unavailable(FeedId feed, LocalDate date) {
        return new Notice(CARRIER_TIMETABLE_UNAVAILABLE, feed, date);
    }

    private static void loseEveryCalendar(SearchedPlanner planner) {
        planner.publishAll().refresh();
        Stream.of(BUS_VERSION, MOBILIS_VERSION, TRAM_VERSION).forEach(version -> planner.schedule
                .noCalendar(version, CalendarIssue.CALENDAR_ISSUE_TOO_MANY_SERVICE_DAYS));
        planner.refresh();
    }

    private static void expire(SearchedPlanner planner) {
        planner.publishAll().refresh();
        planner.clock.advance(Duration.ofDays(14));
    }
}
