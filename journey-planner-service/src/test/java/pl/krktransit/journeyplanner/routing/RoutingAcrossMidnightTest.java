package pl.krktransit.journeyplanner.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.ARRIVE_BY;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.DEPART_AT;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.find;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.ride;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import pl.krktransit.journeyplanner.adapter.outbound.raptor.RaptorJourneyRouter;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.routing.RoutingComparison.Query;
import pl.krktransit.journeyplanner.routing.RoutingComparison.Result;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class RoutingAcrossMidnightTest {
    private static final Duration SPARE = Duration.ofMinutes(20);

    @ParameterizedTest
    @CsvSource({
            "2027-01-12T23:30+01:00, 0:50, 1:20, 2027-01-13T01:20+01:00, 2027-01-13T03:10+01:00",
            "2027-03-27T23:30+01:00, 3:20, 3:50, 2027-03-28T03:50+02:00, 2027-03-28T04:10+02:00",
            "2027-10-30T23:30+02:00, 1:20, 1:50, 2027-10-31T02:50+02:00, 2027-10-31T02:10+01:00"})
    void journeyStartingOneDayAndEndingTheNextIsFoundInBothModes(OffsetDateTime departure, String boarding,
                                                                 String alighting, OffsetDateTime afterChange,
                                                                 OffsetDateTime withoutChange) {
        LocalDate evening = departure.toLocalDate();
        LocalDate morning = evening.plusDays(1);
        Timetable timetable = new SyntheticTimetable().on(evening)
                .trip("late", "1", call("A", "23:30"), call("B", "24:40"))
                .trip("night", "2", call("A", "23:30"), call("D", "27:10"))
                .on(morning).trip("early", "3", call("B", boarding), call("C", alighting)).build();
        Journey changing = new Journey(List.of(ride(find(timetable, "late"), evening, "A", "B"),
                ride(find(timetable, "early"), morning, "B", "C")));
        Journey direct = new Journey(List.of(ride(find(timetable, "night"), evening, "A", "D")));

        assertOnlyJourney(timetable, "C", changing, departure.toInstant(), afterChange.toInstant());
        assertOnlyJourney(timetable, "D", direct, departure.toInstant(), withoutChange.toInstant());
    }

    private static void assertOnlyJourney(Timetable timetable, String destination, Journey journey, Instant departure,
                                          Instant arrival) {
        ConnectionScan.Option option = new ConnectionScan.Option(departure, arrival, journey.rides().size());
        for (Result result : List.of(search(timetable, DEPART_AT, destination, departure.minus(SPARE)),
                search(timetable, ARRIVE_BY, destination, arrival.plus(SPARE)))) {
            assertThat(result.expected()).containsExactly(option);
            assertThat(result.found()).containsExactly(journey);
            assertThat(result.differences()).isEmpty();
        }
    }

    private static Result search(Timetable timetable, SearchMode mode, String destination, Instant moment) {
        return new RoutingComparison(timetable,
                new RaptorJourneyRouter().build(timetable, TransferPolicy.STANDARD.minimum()))
                .compare(new Query(mode, timetable.keysWithCode("A"), timetable.keysWithCode(destination), moment));
    }
}
