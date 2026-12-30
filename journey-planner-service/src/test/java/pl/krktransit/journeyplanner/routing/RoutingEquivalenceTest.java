package pl.krktransit.journeyplanner.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.ARRIVE_BY;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.DEPART_AT;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.DAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.seconds;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import pl.krktransit.journeyplanner.adapter.outbound.raptor.RaptorJourneyRouter;
import pl.krktransit.journeyplanner.application.port.RoutingView;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.RoutingPolicy;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.routing.RoutingComparison.Query;
import pl.krktransit.journeyplanner.routing.RoutingComparison.Result;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class RoutingEquivalenceTest {
    private static final RoutingPolicy LIMITS = RoutingPolicy.STANDARD;
    private static final int QUERIES = 400;

    @ParameterizedTest
    @MethodSource("seededDays")
    void routerAgreesWithTheIndependentScanExceptAtTheRangeEdge(long seed, LocalDate day) {
        RandomTimetable random = new RandomTimetable(seed, day);
        RoutingComparison comparison = new RoutingComparison(random.timetable(), routed(random.timetable()));

        List<Result> results = random.queries(QUERIES).stream().map(comparison::compare).toList();

        for (Result result : results) {
            assertThat(result.differences()).as("seed %d, day %s, %s", seed, day, result.query()).isEmpty();
        }
        for (SearchMode mode : SearchMode.values()) {
            List<Result> searched = results.stream().filter(result -> result.query().mode() == mode).toList();
            assertThat(searched).as("seed %d, %s", seed, mode).anyMatch(result -> !result.found().isEmpty());
        }
    }

    @ParameterizedTest
    @CsvSource({"DEPART_AT, 8:00, 9:50, 10:50, 10:05, 10:45", "ARRIVE_BY, 13:00, 10:15, 11:15, 10:20, 10:55"})
    void journeyBeatenByADepartureJustAfterTheRangeIsNotReported(SearchMode mode, String moment, String departure,
                                                                 String arrival, String laterDeparture,
                                                                 String earlierArrival) {
        Timetable timetable = new SyntheticTimetable().trip("inside", "1", call("A", departure), call("B", arrival))
                .trip("outside", "2", call("A", laterDeparture), call("B", earlierArrival)).build();
        Query query = new Query(mode, timetable.keysWithCode("A"), timetable.keysWithCode("B"), at(moment));

        Result result = new RoutingComparison(timetable, routed(timetable)).compare(query);

        ConnectionScan.Option inside = new ConnectionScan.Option(at(departure), at(arrival), 1);
        assertThat(result.expected()).containsExactly(inside);
        assertThat(result.found()).isEmpty();
        assertThat(result.omittedAtTheEdge()).containsExactly(inside);
        assertThat(result.differences()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(longs = {11, 12})
    void eightSlicesGiveTheSameJourneysAsOneWholeRange(long seed) {
        RandomTimetable random = new RandomTimetable(seed, DAY);
        RoutingView view = routed(random.timetable());

        for (Query query : random.queries(QUERIES)) {
            List<Journey> sliced = IntStream.range(0, LIMITS.slices())
                    .mapToObj(slice -> search(view, query, movedBy(query, slice), LIMITS.slice()))
                    .flatMap(List::stream).toList();
            assertThat(sliced).as("seed %d, %s", seed, query)
                    .containsExactlyInAnyOrderElementsOf(search(view, query, query.moment(), LIMITS.searchRange()));
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {21, 22})
    void journeyFoundByDepartureIsNeverBetterThanTheOnesFoundByItsArrival(long seed) {
        RandomTimetable random = new RandomTimetable(seed, DAY);
        RoutingView view = routed(random.timetable());

        for (Query query : random.queries(QUERIES)) {
            Query departing = new Query(DEPART_AT, query.origins(), query.destinations(), query.moment());
            for (Journey journey : search(view, departing, query.moment(), LIMITS.searchRange())) {
                Query arriving = new Query(ARRIVE_BY, query.origins(), query.destinations(), journey.arrival());
                assertThat(search(view, arriving, journey.arrival(), LIMITS.searchRange()))
                        .as("seed %d, %s, %s", seed, departing, RoutingComparison.option(journey))
                        .anyMatch(other -> !other.departure().isBefore(journey.departure())
                                && !other.arrival().isAfter(journey.arrival())
                                && other.transfers() <= journey.transfers());
            }
        }
    }

    @Test
    void buildsFromReorderedFeedsGiveIdenticalJourneys() {
        long seed = 31;
        RandomTimetable random = new RandomTimetable(seed, DAY);
        RoutingView view = routed(random.timetable());
        RoutingView reordered = routed(random.reordered());

        for (Query query : random.queries(QUERIES)) {
            assertThat(search(reordered, query, query.moment(), LIMITS.searchRange())).as("seed %d, %s", seed, query)
                    .isEqualTo(search(view, query, query.moment(), LIMITS.searchRange()));
        }
    }

    static Stream<Arguments> seededDays() {
        return Stream.of(DAY, LocalDate.of(2027, 3, 27), LocalDate.of(2027, 3, 28), LocalDate.of(2027, 10, 30),
                LocalDate.of(2027, 10, 31)).flatMap(day -> Stream.of(1, 2, 3).map(seed -> Arguments.of(seed, day)));
    }

    private static Instant movedBy(Query query, int slice) {
        Duration distance = LIMITS.slice().multipliedBy(slice);
        return switch (query.mode()) {
            case DEPART_AT -> query.moment().plus(distance);
            case ARRIVE_BY -> query.moment().minus(distance);
        };
    }

    private static List<Journey> search(RoutingView view, Query query, Instant moment, Duration range) {
        return view.search(query.mode(), query.origins(), query.destinations(), moment, range,
                LIMITS.maximumTransfers(), LIMITS.maximumJourney());
    }

    private static RoutingView routed(Timetable timetable) {
        return new RaptorJourneyRouter().build(timetable, TransferPolicy.STANDARD.minimum());
    }

    private static Instant at(String time) {
        return new ServiceDay(DAY).at(seconds(time));
    }
}
