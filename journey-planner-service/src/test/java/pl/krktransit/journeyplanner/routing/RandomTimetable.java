package pl.krktransit.journeyplanner.routing;

import static pl.krktransit.journeyplanner.support.SyntheticTimetable.BUS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.MOBILIS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.BoardingRule;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;
import pl.krktransit.journeyplanner.support.SyntheticTimetable.Call;

final class RandomTimetable {
    private static final int STOPS = 14;
    private static final int LINES = 9;
    private static final int TRIPS = 14;
    private static final int LAST_START = 27 * 3600;
    private static final int HALF_MINUTES_BETWEEN_STOPS = 30;
    private static final int HALF_MINUTES_ON_A_LONG_WAY = 240;

    private final Random random;
    private final LocalDate day;
    private final SyntheticTimetable builder = new SyntheticTimetable();
    private final Timetable timetable;

    RandomTimetable(long seed, LocalDate day) {
        this.random = new Random(seed);
        this.day = day;
        addVersion(version(BUS, "older"), day.minusDays(1));
        addVersion(version(BUS, "current"), day, day.plusDays(1));
        addVersion(version(MOBILIS, "current"), day.minusDays(1), day, day.plusDays(1));
        timetable = builder.build();
    }

    Timetable timetable() {
        return timetable;
    }

    Timetable reordered() {
        SyntheticTimetable other = new SyntheticTimetable();
        shuffled(timetable.stops()).forEach(other::stop);
        shuffled(timetable.trips()).forEach(other::add);
        return other.build();
    }

    List<RoutingComparison.Query> queries(int count) {
        return IntStream.range(0, count).mapToObj(index -> query()).toList();
    }

    private RoutingComparison.Query query() {
        SearchMode mode = SearchMode.values()[random.nextInt(SearchMode.values().length)];
        List<StopKey> keys = shuffled(timetable.stopKeys());
        int origins = 1 + random.nextInt(3);
        int destinations = 1 + random.nextInt(3);
        return new RoutingComparison.Query(mode, Set.copyOf(keys.subList(0, origins)),
                Set.copyOf(keys.subList(origins, origins + destinations)), moment());
    }

    private Instant moment() {
        Instant moment = new ServiceDay(day).at(random.nextInt(LAST_START));
        return random.nextInt(4) == 0 ? moment.plusNanos(1 + random.nextInt(999_999_999)) : moment;
    }

    private void addVersion(VersionId version, LocalDate... days) {
        builder.in(version);
        IntStream.range(0, STOPS).forEach(stop -> builder.stop("S" + stop, stop == 0 ? "" : "C" + stop));
        for (int line = 0; line < LINES; line++) {
            List<String> pattern = pattern();
            for (int trip = 0; trip < TRIPS; trip++) {
                builder.on(someOf(days)).trip(line + "-" + trip, "L" + line, calls(pattern));
            }
        }
    }

    private LocalDate[] someOf(LocalDate[] days) {
        List<LocalDate> chosen = shuffled(List.of(days)).subList(0, 1 + random.nextInt(days.length));
        return chosen.toArray(LocalDate[]::new);
    }

    private List<String> pattern() {
        List<String> pattern = new ArrayList<>();
        int length = 3 + random.nextInt(6);
        while (pattern.size() < length) {
            String next = "S" + random.nextInt(STOPS);
            if (pattern.isEmpty() || !pattern.getLast().equals(next)) {
                pattern.add(next);
            }
        }
        return pattern;
    }

    private Call[] calls(List<String> pattern) {
        Call[] calls = new Call[pattern.size()];
        int arrival = 30 * random.nextInt(LAST_START / 30);
        for (int position = 0; position < calls.length; position++) {
            int departure = arrival + (random.nextInt(5) == 0 ? 30 * random.nextInt(6) : 0);
            calls[position] = new Call(pattern.get(position), arrival, departure, null, rule(), rule());
            arrival = departure + travel();
        }
        return calls;
    }

    private int travel() {
        int halfMinutes = random.nextInt(12) == 0 ? HALF_MINUTES_ON_A_LONG_WAY : HALF_MINUTES_BETWEEN_STOPS;
        return 30 * random.nextInt(halfMinutes) + (random.nextInt(8) == 0 ? 1 : 0);
    }

    private BoardingRule rule() {
        return switch (random.nextInt(10)) {
            case 0 -> BoardingRule.FORBIDDEN;
            case 1 -> BoardingRule.ON_REQUEST;
            default -> BoardingRule.ALLOWED;
        };
    }

    private <T> List<T> shuffled(List<T> items) {
        List<T> shuffled = new ArrayList<>(items);
        Collections.shuffle(shuffled, random);
        return shuffled;
    }
}
