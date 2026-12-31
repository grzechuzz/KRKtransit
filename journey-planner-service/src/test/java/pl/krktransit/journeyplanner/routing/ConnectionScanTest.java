package pl.krktransit.journeyplanner.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.ARRIVE_BY;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.DEPART_AT;
import static pl.krktransit.journeyplanner.domain.timetable.BoardingRule.FORBIDDEN;
import static pl.krktransit.journeyplanner.domain.timetable.BoardingRule.ON_REQUEST;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.DAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.MOBILIS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.seconds;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class ConnectionScanTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("timetablesWorkedOutByHand")
    void bestJourneysWorkedOutByHandAreFoundInBothModes(String rule, SyntheticTimetable timetable, String expected) {
        assertThat(search(timetable.build(), DEPART_AT, "8:00", 2).journeys()).isEqualTo(options(expected));
        assertThat(search(timetable.build(), ARRIVE_BY, "13:00", 5).journeys()).isEqualTo(options(expected));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "DEPART_AT | 8:00:00 | 0 | 8:00:00>8:20:00/1 9:59:59>10:19:59/1 | ''",
            "DEPART_AT | 8:00:00 | 1 | 9:59:59>10:19:59/1 10:00:00>10:20:00/1 | ''",
            "ARRIVE_BY | 10:20:00 | 0 | 9:59:59>10:19:59/1 10:00:00>10:20:00/1 | ''",
            "ARRIVE_BY | 10:20:00 | -1 | 8:00:00>8:20:00/1 9:59:59>10:19:59/1 | ''",
            "DEPART_AT | 12:30:00 | 0 | 14:20:00>15:20:00/1 | 14:20:00>15:20:00/1",
            "ARRIVE_BY | 17:15:00 | 0 | 14:20:00>15:20:00/1 | 14:20:00>15:20:00/1"})
    void rangeEdgesAreExactAndJourneysBeatenFromOutsideAreNamed(SearchMode mode, String time, int nanos,
                                                                String expected, String beaten) {
        Timetable timetable = new SyntheticTimetable()
                .trip("first", "1", call("A", "8:00:00"), call("C", "8:20:00"))
                .trip("last", "1", call("A", "9:59:59"), call("C", "10:19:59"))
                .trip("next", "1", call("A", "10:00:00"), call("C", "10:20:00"))
                .trip("slow", "1", call("A", "14:20:00"), call("C", "15:20:00"))
                .trip("quick", "2", call("A", "14:35:00"), call("C", "15:15:00")).build();

        ConnectionScan.Answer answer = scan(timetable).search(mode, timetable.keysWithCode("A"),
                timetable.keysWithCode("C"), at(time).plusNanos(nanos), Duration.ofHours(2), 4, Duration.ofHours(4));

        assertThat(answer.journeys()).isEqualTo(options(expected));
        assertThat(answer.beatenFromOutside()).isEqualTo(options(beaten));
    }

    static Stream<Arguments> timetablesWorkedOutByHand() {
        return Stream.of(
                Arguments.of("sixty seconds are enough to change", changingAfter("8:11:00"), "8:00>8:30/2"),
                Arguments.of("fifty nine seconds are too few", changingAfter("8:10:59"), ""),
                Arguments.of("faster journey with a change and slower direct one both count", new SyntheticTimetable()
                        .trip("direct", "1", call("A", "8:00"), call("C", "9:00"))
                        .trip("first", "2", call("A", "8:00"), call("B", "8:10"))
                        .trip("second", "3", call("B", "8:20"), call("C", "8:40"))
                        .trip("useless", "3", call("B", "8:25"), call("C", "8:45")), "8:00>9:00/1 8:00>8:40/2"),
                Arguments.of("overtaken vehicle is not worth boarding", new SyntheticTimetable()
                        .trip("slow", "1", call("A", "8:00"), call("B", "8:30"), call("C", "9:00"))
                        .trip("fast", "1", call("A", "8:05"), call("B", "8:15"), call("C", "8:25")), "8:05>8:25/1"),
                Arguments.of("forbidden call does not stop a passenger already aboard", new SyntheticTimetable()
                        .trip("through", "1", call("A", "8:00"), call("B", "8:10").boarding(FORBIDDEN)
                                .alighting(FORBIDDEN), call("C", "8:20").alighting(ON_REQUEST)), "8:00>8:20/1"),
                Arguments.of("forbidden boarding and alighting are judged separately", new SyntheticTimetable()
                        .trip("noBoarding", "1", call("A", "8:00").boarding(FORBIDDEN), call("C", "8:20"))
                        .trip("noAlighting", "1", call("A", "8:30"), call("C", "8:50").alighting(FORBIDDEN))
                        .trip("both", "1", call("A", "9:00").alighting(FORBIDDEN),
                                call("C", "9:20").boarding(FORBIDDEN)),
                        "9:00>9:20/1"),
                Arguments.of("loop uses the latest call at the start and the first at the end", new SyntheticTimetable()
                        .trip("loop", "1", call("A", "8:00"), call("B", "8:10"), call("A", "8:20"), call("C", "8:30"),
                                call("B", "8:40"), call("C", "8:50")), "8:20>8:30/1"),
                Arguments.of("calls within one second keep the order of the trip", new SyntheticTimetable()
                        .trip("dense", "1", call("B", "8:10"), call("A", "8:10"), call("D", "8:10"), call("C", "8:10")),
                        "8:10>8:10/1"),
                Arguments.of("four hours are allowed", new SyntheticTimetable()
                        .trip("long", "1", call("A", "8:07"), call("C", "12:07:00")), "8:07>12:07/1"),
                Arguments.of("a second over four hours is not", new SyntheticTimetable()
                        .trip("long", "1", call("A", "8:07"), call("C", "12:07:01")), ""),
                Arguments.of("four changes are allowed", chainOf(5), "8:00>8:48/5"),
                Arguments.of("five changes are not", chainOf(6), ""),
                Arguments.of("equal codes of two feeds are two stands", new SyntheticTimetable()
                        .trip("first", "1", call("A", "8:00"), call("B", "8:10")).in(version(MOBILIS, "other"))
                        .trip("second", "2", call("B", "8:20"), call("C", "8:30")), ""));
    }

    private static SyntheticTimetable changingAfter(String departure) {
        return new SyntheticTimetable().trip("first", "1", call("A", "8:00"), call("B", "8:10"))
                .trip("second", "2", call("B", departure), call("C", "8:30"));
    }

    private static SyntheticTimetable chainOf(int rides) {
        SyntheticTimetable timetable = new SyntheticTimetable();
        for (int ride = 0; ride < rides; ride++) {
            String from = ride == 0 ? "A" : "X" + ride;
            String to = ride == rides - 1 ? "C" : "X" + (ride + 1);
            timetable.trip("ride" + ride, "1", call(from, "8:" + ride + "0"), call(to, "8:" + ride + "8"));
        }
        return timetable;
    }

    private static ConnectionScan.Answer search(Timetable timetable, SearchMode mode, String time, int hours) {
        return scan(timetable).search(mode, timetable.keysWithCode("A"), timetable.keysWithCode("C"), at(time),
                Duration.ofHours(hours), 4, Duration.ofHours(4));
    }

    private static ConnectionScan scan(Timetable timetable) {
        return new ConnectionScan(ConnectionNetwork.of(timetable), Duration.ofSeconds(60));
    }

    private static Set<ConnectionScan.Option> options(String text) {
        return Arrays.stream(text.split(" ")).filter(option -> !option.isEmpty()).map(ConnectionScanTest::option)
                .collect(Collectors.toSet());
    }

    private static ConnectionScan.Option option(String text) {
        String[] parts = text.split("[>/]");
        return new ConnectionScan.Option(at(parts[0]), at(parts[1]), Integer.parseInt(parts[2]));
    }

    private static Instant at(String time) {
        return new ServiceDay(DAY).at(seconds(time));
    }
}
