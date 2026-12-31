package pl.krktransit.journeyplanner.adapter.outbound.raptor;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import pl.krktransit.journeyplanner.application.port.RoutingView;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

record RoutedSearch(Timetable timetable, RoutingView view, Duration slice, Duration maximumJourney) {
    static final Duration MINIMUM_TRANSFER = Duration.ofSeconds(60);
    private static final int MAXIMUM_TRANSFERS = 4;

    static RoutedSearch over(Timetable timetable) {
        return over(timetable, new RaptorJourneyRouter().build(timetable, MINIMUM_TRANSFER));
    }

    static RoutedSearch over(Timetable timetable, RoutingView view) {
        return new RoutedSearch(timetable, view, Duration.ofHours(2), Duration.ofHours(4));
    }

    RoutedSearch limitedTo(Duration nextSlice, Duration nextMaximumJourney) {
        return new RoutedSearch(timetable, view, nextSlice, nextMaximumJourney);
    }

    List<Journey> journeys(SearchMode mode, String fromCode, String toCode, Instant moment) {
        return view.search(mode, timetable.keysWithCode(fromCode), timetable.keysWithCode(toCode), moment, slice,
                MAXIMUM_TRANSFERS, maximumJourney);
    }

    static Instant at(String time) {
        return new ServiceDay(SyntheticTimetable.DAY).at(SyntheticTimetable.seconds(time));
    }
}
