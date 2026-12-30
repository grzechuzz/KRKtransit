package pl.krktransit.journeyplanner.domain.ranking;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.domain.ranking.RankedJourneys.changing;
import static pl.krktransit.journeyplanner.domain.ranking.RankedJourneys.direct;
import static pl.krktransit.journeyplanner.domain.ranking.RankedJourneys.journey;
import static pl.krktransit.journeyplanner.domain.ranking.RankedJourneys.names;
import static pl.krktransit.journeyplanner.domain.ranking.RankedJourneys.ride;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import pl.krktransit.journeyplanner.domain.ranking.RankedJourneys.Place;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class JourneyCardsTest {
    private final JourneyCards cards = new JourneyCards(TransferPolicy.STANDARD);

    @ParameterizedTest
    @CsvSource({
            "DEPART_AT, 8:00, 8:35, plain short",
            "DEPART_AT, 8:00, 8:36, short plain",
            "ARRIVE_BY, 7:55, 8:30, plain short",
            "ARRIVE_BY, 7:54, 8:30, short plain"
    })
    void shortTransferYieldsOnlyToAJourneyAtMostFiveMinutesWorse(SearchMode mode, String departure, String arrival,
                                                                  String expected) {
        Journey shortOne = changing("short", "8:00", "8:10", "8:12", "8:30");
        Journey plain = direct("plain", departure, arrival);

        List<JourneyCard> found = cards.of(List.of(plain, shortOne), Preference.FASTEST, mode);

        assertThat(names(found.stream().map(JourneyCard::journey))).containsExactly(expected.split(" "));
    }

    @Test
    void shortJourneysStayInRankedOrderWhenEveryJourneyIsShort() {
        Journey first = changing("first", "8:00", "8:10", "8:11", "8:30");
        Journey second = journey(
                ride("4", "second-first", Place.coded("100-01"), "8:01", Place.coded("160-01"), "8:11"),
                ride("5", "second", Place.coded("160-01"), "8:13", Place.coded("200-01"), "8:32"));

        List<JourneyCard> found = cards.of(List.of(second, first), Preference.FASTEST, SearchMode.DEPART_AT);

        assertThat(found).extracting(JourneyCard::journey).containsExactly(first, second);
    }

    @Test
    void journeysSharingFeedLineAndStopGroupsOfEveryRideShareACard() {
        Journey main = between("1", "main", Place.coded("100-01"), Place.coded("200-01"), "8:30");
        Journey otherStand = between("1", "other-stand", Place.coded("100-02"), Place.coded("200-02"), "8:31");
        Journey otherLine = between("9", "other-line", Place.coded("100-01"), Place.coded("200-01"), "8:32");
        Journey otherGroup = between("1", "other-group", Place.coded("100-01"), Place.coded("300-01"), "8:33");
        Journey otherFeed = journey(ride(SyntheticTimetable.version(SyntheticTimetable.MOBILIS, "current"), "1",
                "other-feed", Place.coded("100-01"), "8:00", Place.coded("200-01"), "8:34"));
        Journey uncoded = between("1", "uncoded", Place.uncoded("100"), Place.coded("200-01"), "8:35");
        Journey sameUncoded = between("1", "same-uncoded", Place.uncoded("100"), Place.coded("200-01"), "8:36");

        List<JourneyCard> found = cards.of(
                List.of(sameUncoded, uncoded, otherFeed, otherGroup, otherLine, otherStand, main),
                Preference.FASTEST, SearchMode.DEPART_AT);

        assertThat(found).containsExactly(
                new JourneyCard(main, List.of(otherStand)),
                new JourneyCard(otherLine, List.of()),
                new JourneyCard(otherGroup, List.of()),
                new JourneyCard(otherFeed, List.of()),
                new JourneyCard(uncoded, List.of(sameUncoded)));
    }

    @Test
    void cardShowsTheNextThreeDeparturesByRankingInDepartureOrder() {
        Journey main = direct("main", "8:10", "8:30");
        Journey second = direct("second", "8:25", "8:40");
        Journey third = direct("third", "8:05", "8:45");
        Journey fourth = direct("fourth", "8:15", "8:50");
        Journey fifth = direct("fifth", "8:00", "8:55");

        List<JourneyCard> found = cards.of(List.of(fifth, fourth, third, second, main), Preference.FASTEST,
                SearchMode.DEPART_AT);

        assertThat(found).containsExactly(new JourneyCard(main, List.of(third, fourth, second)));
    }

    @Test
    void atMostFiveCardsAreKeptAfterGrouping() {
        List<Journey> journeys = IntStream.range(0, 14)
                .mapToObj(number -> direct("line-" + number / 2, "trip-" + number, "8:00", "8:" + (30 + number)))
                .toList();

        List<JourneyCard> found = cards.of(journeys, Preference.FASTEST, SearchMode.DEPART_AT);

        assertThat(names(found.stream().map(JourneyCard::journey)))
                .containsExactly("trip-0", "trip-2", "trip-4", "trip-6", "trip-8");
    }

    private static Journey between(String line, String tripId, Place from, Place to, String arrival) {
        return journey(ride(line, tripId, from, "8:00", to, arrival));
    }
}
