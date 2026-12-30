package pl.krktransit.journeyplanner.adapter.outbound.raptor;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.adapter.outbound.raptor.RoutedSearch.at;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.ARRIVE_BY;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.DEPART_AT;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.BUS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.DAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.MOBILIS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.find;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.ride;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.Ride;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.BoardingRule;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class RaptorJourneyRouterTest {
    @ParameterizedTest
    @CsvSource({"8:08:00, false", "8:10:59, false", "8:11:00, true"})
    void nextVehicleIsCaughtOnlyAfterTheMinimumWhileTheFirstNeedsNoSpare(String departure, boolean caught) {
        Timetable timetable = new SyntheticTimetable().trip("first", "1", call("A", "8:00"), call("B", "8:10"))
                .trip("second", "2", call("B", departure), call("C", "8:30")).build();
        List<Journey> expected = caught ? List.of(new Journey(List.of(ride(find(timetable, "first"), DAY, "A", "B"),
                ride(find(timetable, "second"), DAY, "B", "C")))) : List.of();
        RoutedSearch search = RoutedSearch.over(timetable);

        assertThat(search.journeys(DEPART_AT, "A", "C", at("8:00"))).isEqualTo(expected);
        assertThat(search.journeys(ARRIVE_BY, "A", "C", at("8:30"))).isEqualTo(expected);
    }

    @Test
    void transferAcrossMidnightJoinsTripsOfTwoServiceDays() {
        Timetable timetable = new SyntheticTimetable()
                .trip("late", "1", call("A", "23:50"), call("B", "24:05")).on(DAY.plusDays(1))
                .trip("early", "2", call("B", "0:10"), call("C", "0:20")).build();
        Journey expected = new Journey(List.of(ride(find(timetable, "late"), DAY, "A", "B"),
                ride(find(timetable, "early"), DAY.plusDays(1), "B", "C")));
        RoutedSearch search = RoutedSearch.over(timetable);

        assertThat(search.journeys(DEPART_AT, "A", "C", at("23:45"))).containsExactly(expected);
        assertThat(search.journeys(ARRIVE_BY, "A", "C", at("24:30"))).containsExactly(expected);
    }

    @Test
    void transferJoinsTwoVersionsOfOneFeedButNeverTwoFeeds() {
        assertThat(transferInto(version(BUS, "older"))).singleElement()
                .satisfies(journey -> assertThat(journey.rides()).extracting(ride -> ride.trip().version())
                        .containsExactly(version(BUS, "current"), version(BUS, "older")));
        assertThat(transferInto(version(MOBILIS, "current"))).isEmpty();
    }

    @Test
    void loopAndShortenedTripKeepTheCallsActuallyUsed() {
        Timetable timetable = new SyntheticTimetable()
                .trip("loop", "161", call("L", "8:00").boarding(BoardingRule.FORBIDDEN), call("M", "8:10"),
                        call("L", "8:20"), call("N", "8:30"), call("M", "8:40"))
                .trip("short", "161", call("M", "9:10").sequence(7), call("L", "9:20").sequence(8),
                        call("N", "9:30").sequence(9)).build();
        RoutedSearch search = RoutedSearch.over(timetable);

        assertThat(search.journeys(DEPART_AT, "L", "M", at("7:55"))).containsExactly(single(timetable, "loop", 2, 4));
        assertThat(search.journeys(ARRIVE_BY, "M", "L", at("8:25"))).containsExactly(single(timetable, "loop", 1, 2));
        assertThat(search.journeys(DEPART_AT, "M", "N", at("9:00"))).singleElement().satisfies(journey -> {
            assertThat(journey.rides().getFirst().boardingVisit().stopSequence()).isEqualTo(7);
            assertThat(journey.rides().getFirst().alightingVisit().stopSequence()).isEqualTo(9);
        });
    }

    @Test
    void fractionOfASecondNeverReachesOutsideTheRange() {
        Timetable timetable = new SyntheticTimetable().trip("early", "1", call("A", "8:00:00"), call("B", "8:10:00"))
                .trip("late", "1", call("A", "8:00:01"), call("B", "8:10:01")).build();
        RoutedSearch search = RoutedSearch.over(timetable).limitedTo(Duration.ofSeconds(1), Duration.ofHours(4));

        assertThat(search.journeys(DEPART_AT, "A", "B", at("8:00:00").plusNanos(1)))
                .containsExactly(single(timetable, "late", 0, 1));
        assertThat(search.journeys(ARRIVE_BY, "A", "B", at("8:10:01").minusNanos(1)))
                .containsExactly(single(timetable, "early", 0, 1));
    }

    private static List<Journey> transferInto(VersionId other) {
        Timetable timetable = new SyntheticTimetable().trip("same", "1", call("A", "8:00"), call("B", "8:10"))
                .in(other).trip("same", "2", call("B", "8:15"), call("C", "8:30")).build();
        return RoutedSearch.over(timetable).journeys(DEPART_AT, "A", "C", at("8:00"));
    }

    private static Journey single(Timetable timetable, String tripId, int boarding, int alighting) {
        return new Journey(List.of(new Ride(find(timetable, tripId), new ServiceDay(DAY), boarding, alighting)));
    }
}
