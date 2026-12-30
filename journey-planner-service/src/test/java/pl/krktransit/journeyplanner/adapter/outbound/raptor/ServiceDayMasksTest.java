package pl.krktransit.journeyplanner.adapter.outbound.raptor;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.ARRIVE_BY;
import static pl.krktransit.journeyplanner.domain.routing.SearchMode.DEPART_AT;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.DAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.naviqore.raptor.router.RaptorRouter;
import pl.krktransit.journeyplanner.application.port.RoutingUsage;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class ServiceDayMasksTest {
    private static final LocalDate FIRST = LocalDate.of(2027, 3, 21);
    private static final int LOADED_DAYS = 15;

    @Test
    void concurrentSearchesAgreeAndNeverNeedMoreThanTheLimit() throws Exception {
        Timetable timetable = fifteenDaysAcrossTheClockChange();
        NumberedTimetable numbered = new NumberedTimetable(timetable);
        ServiceDayMasks masks = new ServiceDayMasks(numbered);
        RaptorRouter router = RouterAssembly.assemble(numbered, masks, RoutedSearch.MINIMUM_TRANSFER);
        RoutedSearch shared = RoutedSearch.over(timetable,
                new RaptorRoutingView(numbered, masks, router, RoutedSearch.MINIMUM_TRANSFER));
        assertThat(masks.requested()).isEqualTo(LOADED_DAYS);
        List<Instant> moments = IntStream.range(-5, LOADED_DAYS + 5)
                .mapToObj(day -> new ServiceDay(FIRST.plusDays(day)).at(SyntheticTimetable.seconds("8:00"))).toList();
        List<List<Journey>> expected = moments.stream()
                .map(moment -> RoutedSearch.over(timetable).journeys(DEPART_AT, "A", "B", moment)).toList();

        assertThat(expected).filteredOn(journeys -> !journeys.isEmpty()).hasSize(LOADED_DAYS);
        for (List<List<Journey>> found : searchedConcurrently(shared, moments)) {
            assertThat(found).isEqualTo(expected);
        }
        assertThat(masks.requested()).isEqualTo(17);
        assertThat(shared.view().usage()).isEqualTo(new RoutingUsage(17, 17));
    }

    @Test
    void timetableWithoutAnyTripFindsNothing() {
        RoutedSearch search = RoutedSearch.over(new SyntheticTimetable().stop("A").stop("B").build());

        assertThat(search.view().usage()).isEqualTo(new RoutingUsage(0, 17));
        assertThat(search.journeys(DEPART_AT, "A", "B", new ServiceDay(DAY).start())).isEmpty();
        assertThat(search.journeys(ARRIVE_BY, "A", "B", new ServiceDay(DAY).start())).isEmpty();
    }

    private static Timetable fifteenDaysAcrossTheClockChange() {
        SyntheticTimetable timetable = new SyntheticTimetable();
        for (int day = 0; day < LOADED_DAYS; day++) {
            timetable.on(FIRST.plusDays(day)).trip("trip-" + day, "1", call("A", "8:" + (10 + day)), call("B", "9:00"));
        }
        return timetable.build();
    }

    private static List<List<List<Journey>>> searchedConcurrently(RoutedSearch shared, List<Instant> moments)
            throws Exception {
        Callable<List<List<Journey>>> everyMoment = () -> moments.stream()
                .map(moment -> shared.journeys(DEPART_AT, "A", "B", moment)).toList();
        List<List<List<Journey>>> results = new ArrayList<>();
        try (ExecutorService callers = Executors.newFixedThreadPool(8)) {
            for (Future<List<List<Journey>>> result : callers.invokeAll(
                    IntStream.range(0, 32).mapToObj(caller -> everyMoment).toList())) {
                results.add(result.get());
            }
        }
        return results;
    }
}
