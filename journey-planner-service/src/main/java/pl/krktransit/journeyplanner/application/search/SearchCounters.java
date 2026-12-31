package pl.krktransit.journeyplanner.application.search;

import java.time.Duration;
import java.util.stream.Stream;
import pl.krktransit.journeyplanner.domain.ranking.JourneyCard;
import pl.krktransit.journeyplanner.domain.routing.Journey;

final class SearchCounters {
    private long searches;
    private long withoutRoute;
    private long failed;
    private long timedOut;
    private long refusedAsBusy;
    private long within100Millis;
    private long within300Millis;
    private long withinSecond;
    private long overSecond;
    private long scheduleLegs;

    synchronized void refusedAsBusy() {
        refusedAsBusy++;
    }

    synchronized void ended(SearchOutcome outcome, Duration computed, boolean pastDeadline) {
        switch (outcome) {
            case SearchOutcome.Answered answered -> {
                countSearch(computed);
                countResult(answered.result(), pastDeadline);
            }
            case SearchOutcome.Failed _ -> {
                countSearch(computed);
                failed++;
            }
            case SearchOutcome.Refused _ -> { }
        }
    }

    synchronized void answerFailed() {
        failed++;
    }

    synchronized SearchTotals drain() {
        SearchTotals totals = new SearchTotals(searches, withoutRoute, failed, timedOut, refusedAsBusy,
                new SearchTotals.ComputeTimes(within100Millis, within300Millis, withinSecond, overSecond), scheduleLegs);
        reset();
        return totals;
    }

    private void countSearch(Duration computed) {
        searches++;
        within100Millis += isWithin(100, computed) ? 1 : 0;
        within300Millis += isWithin(300, computed) ? 1 : 0;
        withinSecond += isWithin(1000, computed) ? 1 : 0;
        overSecond += isWithin(1000, computed) ? 0 : 1;
    }

    private static boolean isWithin(long millis, Duration computed) {
        return computed.compareTo(Duration.ofMillis(millis)) <= 0;
    }

    private void countResult(SearchResult result, boolean pastDeadline) {
        withoutRoute += result.status() == SearchStatus.NO_CONNECTION_IN_RANGE ? 1 : 0;
        timedOut += pastDeadline && result.incompleteRange() ? 1 : 0;
        scheduleLegs += result.cards().stream().flatMap(SearchCounters::journeys)
                .mapToLong(journey -> journey.rides().size()).sum();
    }

    private static Stream<Journey> journeys(JourneyCard card) {
        return Stream.concat(Stream.of(card.journey()), card.otherDepartures().stream());
    }

    private void reset() {
        searches = 0;
        withoutRoute = 0;
        failed = 0;
        timedOut = 0;
        refusedAsBusy = 0;
        within100Millis = 0;
        within300Millis = 0;
        withinSecond = 0;
        overSecond = 0;
        scheduleLegs = 0;
    }
}
