package pl.krktransit.journeyplanner.adapter.outbound.raptor;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.adapter.outbound.raptor.RoutedSearch.at;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;

import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class JourneyDurationLimitTest {
    private static final Duration SLICE = Duration.ofMinutes(15);

    @ParameterizedTest
    @CsvSource({
            "DEPART_AT, 8:00, PT4H, 12:07:00, 1", "DEPART_AT, 8:00, PT4H, 12:07:01, 0",
            "ARRIVE_BY, 12:15, PT4H, 12:07:00, 1", "ARRIVE_BY, 12:15, PT4H, 12:07:01, 0",
            "DEPART_AT, 8:00, PT3H, 11:07:00, 1", "DEPART_AT, 8:00, PT3H, 11:07:01, 0"})
    void limitCountsFromTheFirstDepartureToTheLastArrival(SearchMode mode, String moment, Duration limit,
                                                          String arrival, int found) {
        Timetable direct = new SyntheticTimetable().trip("direct", "1", call("A", "8:07"), call("C", arrival)).build();
        Timetable changing = new SyntheticTimetable().trip("first", "1", call("A", "8:07"), call("B", "9:00"))
                .trip("second", "2", call("B", "10:00"), call("C", arrival)).build();

        assertThat(RoutedSearch.over(direct).limitedTo(SLICE, limit).journeys(mode, "A", "C", at(moment)))
                .hasSize(found);
        assertThat(RoutedSearch.over(changing).limitedTo(SLICE, limit).journeys(mode, "A", "C", at(moment)))
                .hasSize(found);
    }
}
