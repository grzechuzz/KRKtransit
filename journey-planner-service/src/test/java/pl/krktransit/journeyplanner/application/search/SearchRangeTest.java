package pl.krktransit.journeyplanner.application.search;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.BUS_VERSION;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.at;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.request;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.timetable;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.trips;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.window;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.ARRIVE_BY;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.DEPART_AT;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.DAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.EnumSource;
import pl.krktransit.journeyplanner.domain.routing.RoutingPolicy;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;

class SearchRangeTest {
    private static final LocalDate LAST_DAY = DAY.plusDays(13);

    private final SearchedPlanner planner = new SearchedPlanner();

    @AfterEach
    void stop() {
        planner.close();
    }

    @ParameterizedTest
    @CsvSource({"DEPART_AT, 12:00, 12:00, 14:00, 13:45", "ARRIVE_BY, 14:00, 12:00, 14:00, 12:15"})
    void fullRangeIsSearchedInEightSlicesAwayFromTheRequestedMoment(SearchMode mode, String time, String from,
                                                                    String to, String lastSlice) {
        planner.publishAll().refresh();

        SearchResult result = planner.search(request(mode, "A", "B", at(time)));

        assertThat(planner.slices).hasSize(8).startsWith(at(time)).endsWith(at(lastSlice));
        assertThat(result.searched()).contains(new SearchedRange(at(from), at(to)));
        assertThat(result.incompleteRange()).isFalse();
        assertThat(trips(result)).containsExactly("direct");
    }

    @ParameterizedTest
    @EnumSource(SearchMode.class)
    void fractionOfASecondIsKeptInTheSearchedRange(SearchMode mode) {
        planner.publishAll().refresh();
        Instant moment = at("13:05").plusMillis(400);

        SearchResult result = planner.search(request(mode, "A", "B", moment));

        assertThat(result.searched()).contains(mode == DEPART_AT
                ? new SearchedRange(moment, moment.plus(Duration.ofHours(2)))
                : new SearchedRange(moment.minus(Duration.ofHours(2)), moment));
        assertThat(result.status()).isEqualTo(SearchStatus.NO_CONNECTION_IN_RANGE);
    }

    @ParameterizedTest
    @CsvSource({
            "DEPART_AT, 12:45, 2, 12:45, 13:15, OK", "DEPART_AT, 12:15, 2, 12:15, 12:45, SEARCH_LIMIT_REACHED",
            "ARRIVE_BY, 13:45, 2, 13:15, 13:45, OK", "ARRIVE_BY, 14:15, 2, 13:45, 14:15, SEARCH_LIMIT_REACHED"})
    void spentBudgetShortensTheRangeAndKeepsWhatWasFound(SearchMode mode, String time, int slices, String from,
                                                         String to, SearchStatus status) {
        planner.publishAll().refresh();
        planner.exhaustBudgetAfter(slices);

        SearchResult result = planner.search(request(mode, "A", "B", at(time)));

        assertThat(planner.slices).hasSize(slices);
        assertThat(result.searched()).contains(new SearchedRange(at(from), at(to)));
        assertThat(result.incompleteRange()).isTrue();
        assertThat(result.status()).isEqualTo(status);
        assertThat(result.cards()).hasSize(status == SearchStatus.OK ? 1 : 0);
    }

    @ParameterizedTest
    @CsvSource({"2027-03-28T06:59, true", "2027-03-28T07:00, false",
            "2027-10-31T04:59, true", "2027-10-31T05:00, false"})
    void nightEndsAtTheSameServiceTimeWhenTheClocksChange(LocalDateTime departure, boolean night) {
        SearchRange range = new SearchRange(DEPART_AT, departure.atZone(ServiceDay.ZONE).toInstant(),
                RoutingPolicy.STANDARD);

        assertThat(range.dayOfNightTrips().isPresent()).isEqualTo(night);
    }

    @Test
    void budgetSpentInTheLastSliceLeavesACompleteRange() {
        planner.publishAll().refresh();
        planner.exhaustBudgetAfter(8);

        SearchResult result = planner.search(request(DEPART_AT, "A", "B", at("8:00")));

        assertThat(result.status()).isEqualTo(SearchStatus.NO_CONNECTION_IN_RANGE);
        assertThat(result.incompleteRange()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(longs = {-3600, 3600})
    void changedSystemClockDoesNotAffectTheBudget(long seconds) {
        planner.publishAll().refresh();
        planner.afterSlice = () -> planner.clock.advance(Duration.ofSeconds(planner.slices.size() == 1 ? seconds : 0));

        SearchResult whole = planner.search(request(DEPART_AT, "A", "B", at("13:00")));
        planner.exhaustBudgetAfter(2);
        SearchResult cut = planner.search(request(DEPART_AT, "A", "B", at("13:00")));

        assertThat(whole.interruption()).isEmpty();
        assertThat(whole.incompleteRange()).isFalse();
        assertThat(cut.interruption()).contains(Interruption.TIME_LIMIT);
        assertThat(planner.slices).hasSize(2);
    }

    @Test
    void rangeIsAbsentWhenNoSliceWasSearched() {
        planner.publishAll().refresh();
        SearchBudget spentInTheQueue = planner.budget();
        planner.nanoTime.advance(SearchedPlanner.BUDGET);

        SearchResult late = planner.search(request(DEPART_AT, "A", "B", at("13:00")), spentInTheQueue);
        SearchResult unserved = planner.search(request(DEPART_AT, "IDLE", "B", at("13:00")));

        assertThat(late.searched()).isEmpty();
        assertThat(late.incompleteRange()).isTrue();
        assertThat(unserved.searched()).isEmpty();
        assertThat(unserved.incompleteRange()).isFalse();
        assertThat(planner.slices).isEmpty();
    }

    @Test
    void disconnectedCallerStopsTheSearchBeforeTheNextSlice() {
        planner.publishAll().refresh();
        planner.afterSlice = () -> planner.disconnected = planner.slices.size() == 3;

        SearchResult result = planner.search(request(DEPART_AT, "A", "B", at("8:00")));

        assertThat(planner.slices).hasSize(3);
        assertThat(result.interruption()).contains(Interruption.CALLER_GONE);
    }

    @Test
    void arrivalJustAfterMidnightUsesYesterdaysTrips() {
        planner.publish(BUS_VERSION, timetable(BUS_VERSION, window())
                .trip("evening", "1", call("A", "23:10"), call("B", "23:40"))
                .trip("late", "2", call("A", "23:50"), call("B", "24:20"))).publishMobilis().publishTram().refresh();

        SearchResult result = planner.search(request(ARRIVE_BY, "A", "B", at("0:30")));

        assertThat(trips(result)).containsExactly("late", "evening");
        assertThat(result.cards()).allSatisfy(card -> assertThat(card.journey().rides().getFirst().day().date())
                .isEqualTo(DAY.minusDays(1)));
        assertThat(result.searched()).contains(new SearchedRange(at(DAY.minusDays(1), "22:30"), at("0:30")));
        assertThat(result.incompleteRange()).isFalse();
    }

    @Test
    void lastLoadedDayFindsJourneysEndingAfterMidnightAndSkipsLaterSlices() {
        planner.publish(BUS_VERSION, timetable(BUS_VERSION, window())
                .trip("late", "2", call("A", "23:50"), call("B", "24:20"))).publishMobilis().publishTram().refresh();

        SearchResult result = planner.search(request(DEPART_AT, "A", "B", at(LAST_DAY, "23:20")));

        assertThat(trips(result)).containsExactly("late");
        assertThat(planner.slices).containsExactly(at(LAST_DAY, "23:20"), at(LAST_DAY, "23:35"),
                at(LAST_DAY, "23:50"));
        assertThat(result.searched()).contains(new SearchedRange(at(LAST_DAY, "23:20"), at(LAST_DAY, "24:05")));
        assertThat(result.incompleteRange()).isTrue();
    }
}
