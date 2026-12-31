package pl.krktransit.journeyplanner.domain.ranking;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.domain.ranking.RankedJourneys.changing;
import static pl.krktransit.journeyplanner.domain.ranking.RankedJourneys.direct;
import static pl.krktransit.journeyplanner.domain.ranking.RankedJourneys.journey;
import static pl.krktransit.journeyplanner.domain.ranking.RankedJourneys.names;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.Ride;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class JourneyOrderTest {
    private static final List<String> HASHES = Stream.of("one", "two")
            .map(label -> SyntheticTimetable.version(SyntheticTimetable.BUS, label).hash())
            .sorted()
            .toList();

    @ParameterizedTest
    @CsvSource({
            "FASTEST, DEPART_AT, early quick direct middle later late busy",
            "FASTEST, ARRIVE_BY, busy later late middle quick direct early",
            "FEWER_TRANSFERS, DEPART_AT, quick direct later late early middle busy",
            "FEWER_TRANSFERS, ARRIVE_BY, later late quick direct busy middle early",
            "LESS_WALKING, DEPART_AT, early quick direct middle later late busy",
            "LESS_WALKING, ARRIVE_BY, busy later late middle quick direct early"
    })
    void eachPreferenceOrdersJourneysAccordingToTheSearchMode(Preference preference, SearchMode mode, String expected) {
        List<Journey> journeys = List.of(
                changing("busy", "8:25", "8:30", "8:40", "8:50"),
                direct("late", "8:20", "8:50"),
                direct("direct", "8:05", "8:40"),
                changing("early", "8:00", "8:10", "8:20", "8:30"),
                direct("later", "8:22", "8:50"),
                changing("middle", "8:20", "8:25", "8:35", "8:45"),
                direct("quick", "8:05", "8:35"));

        var ordered = journeys.stream().sorted(JourneyOrder.of(preference, mode));

        assertThat(names(ordered)).containsExactly(expected.split(" "));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7})
    void tiedJourneysAreDecidedByTheFirstDifferingKeyFieldOfTheFirstDifferingRide(int field) {
        Journey winner = journey(tied(pattern(field, 0, 1)));
        Journey loser = journey(tied(pattern(field, 1, 0)));

        for (Preference preference : Preference.values()) {
            for (SearchMode mode : SearchMode.values()) {
                Comparator<Journey> order = JourneyOrder.of(preference, mode);
                assertThat(order.compare(winner, loser)).isNegative();
                assertThat(order.compare(loser, winner)).isPositive();
            }
        }
    }

    @Test
    void tiedJourneysInAnyInputOrderGiveTheSameCards() {
        List<Journey> tied = new ArrayList<>(IntStream.range(0, 30)
                .mapToObj(number -> direct("line-" + number % 7, "trip-" + number, "8:00", "8:30"))
                .toList());
        JourneyCards cards = new JourneyCards(TransferPolicy.STANDARD);
        List<JourneyCard> expected = cards.of(tied, Preference.FASTEST, SearchMode.DEPART_AT);
        Random random = new Random(12);
        assertThat(expected).hasSize(5);

        for (int attempt = 0; attempt < 100; attempt++) {
            Collections.shuffle(tied, random);
            assertThat(cards.of(tied, Preference.FASTEST, SearchMode.DEPART_AT)).isEqualTo(expected);
        }
    }

    private static int[] pattern(int field, int atField, int afterField) {
        return IntStream.range(0, 8).map(index -> index < field ? 0 : index == field ? atField : afterField).toArray();
    }

    private static Ride tied(int[] key) {
        FeedId feed = key[0] == 0 ? SyntheticTimetable.MOBILIS : SyntheticTimetable.BUS;
        String from = "from-" + key[1];
        String to = "to-" + key[2];
        int daysBefore = 1 - key[4];
        String tripId = "trip-" + key[5];
        String departure = 8 + 24 * daysBefore + ":00";
        String arrival = 8 + 24 * daysBefore + ":30";
        var date = SyntheticTimetable.DAY.minusDays(daysBefore);
        var timetable = new SyntheticTimetable()
                .in(new VersionId(feed, HASHES.get(key[3])))
                .on(date)
                .stop("boarding", from)
                .stop("alighting", to)
                .trip(tripId, "1",
                        SyntheticTimetable.call("boarding", departure).sequence(1 + key[6]),
                        SyntheticTimetable.call("alighting", arrival).sequence(5 + key[7]))
                .build();
        return SyntheticTimetable.ride(SyntheticTimetable.find(timetable, tripId), date, "boarding", "alighting");
    }
}
