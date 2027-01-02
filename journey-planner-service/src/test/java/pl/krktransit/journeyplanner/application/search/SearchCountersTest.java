package pl.krktransit.journeyplanner.application.search;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.at;
import static pl.krktransit.journeyplanner.application.search.SearchedPlanner.request;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.DEPART_AT;

import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import pl.krktransit.journeyplanner.application.search.SearchTotals.ComputeTimes;
import pl.krktransit.journeyplanner.domain.ranking.JourneyCard;

class SearchCountersTest {
    private static final Duration QUICK = Duration.ofMillis(5);

    private final SearchCounters counters = new SearchCounters();

    @Test
    void countsCoverOnlyTheTimeSinceThePreviousReading() {
        counters.ended(empty(SearchStatus.NO_CONNECTION_IN_RANGE), QUICK);
        counters.refusedAsBusy();

        SearchTotals first = counters.drain();

        assertThat(first.searches()).isEqualTo(1);
        assertThat(first.withoutRoute()).isEqualTo(1);
        assertThat(first.refusedAsBusy()).isEqualTo(1);
        assertThat(counters.drain()).isEqualTo(new SearchTotals(0, 0, 0, 0, 0, new ComputeTimes(0, 0, 0, 0), 0));
    }

    @Test
    void computeTimesAreCumulativeWithInclusiveLimits() {
        LongStream.of(0, 100_000, 100_001, 300_000, 300_001, 1_000_000, 1_000_001)
                .mapToObj(micros -> Duration.of(micros, ChronoUnit.MICROS))
                .forEach(computed -> counters.ended(empty(SearchStatus.STOP_NOT_SERVED), computed));

        assertThat(counters.drain().computeTimes()).isEqualTo(new ComputeTimes(2, 4, 6, 1));
    }

    @Test
    void busyRefusalsAndInvalidRequestsAreNotSearches() {
        counters.refusedAsBusy();
        counters.ended(new SearchOutcome.Refused(SearchRejected.Reason.UNKNOWN_STOP), QUICK);

        assertThat(counters.drain()).isEqualTo(new SearchTotals(0, 0, 0, 0, 1, new ComputeTimes(0, 0, 0, 0), 0));
    }

    @Test
    void failedSearchIsAnEndedSearch() {
        counters.ended(new SearchOutcome.Failed(), QUICK);

        assertThat(counters.drain()).isEqualTo(new SearchTotals(1, 0, 1, 0, 0, new ComputeTimes(1, 1, 1, 0), 0));
    }

    @ParameterizedTest
    @CsvSource({"TIME_LIMIT, 1", "CALLER_GONE, 0"})
    void onlyASearchCutShortByTheTimeLimitIsATimeout(Interruption interruption, long timedOut) {
        counters.ended(new SearchOutcome.Answered(
                SearchResult.interrupted(interruption, List.of(), Optional.empty())), QUICK);

        assertThat(counters.drain().timedOut()).isEqualTo(timedOut);
    }

    @Test
    void ridesOfEveryJourneyInAnAnswerAreCounted() {
        try (SearchedPlanner planner = new SearchedPlanner()) {
            SearchResult found = planner.publishAll().refresh().search(request(DEPART_AT, "A", "B", at("13:00")));
            JourneyCard card = found.cards().getFirst();
            JourneyCard repeated = new JourneyCard(card.journey(), List.of(card.journey(), card.journey()));

            counters.ended(new SearchOutcome.Answered(new SearchResult(SearchStatus.OK, List.of(card, repeated),
                    List.of(), found.snapshotTime(), true, found.searched(),
                    Optional.of(Interruption.TIME_LIMIT))), QUICK);

            SearchTotals totals = counters.drain();
            assertThat(totals.scheduleLegs()).isEqualTo(4);
            assertThat(totals.timedOut()).isEqualTo(1);
        }
    }

    private static SearchOutcome empty(SearchStatus status) {
        return new SearchOutcome.Answered(SearchResult.withoutSearching(status, List.of(), Optional.empty()));
    }
}
