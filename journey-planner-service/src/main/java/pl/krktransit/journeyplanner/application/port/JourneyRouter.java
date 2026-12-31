package pl.krktransit.journeyplanner.application.port;

import java.time.Duration;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;

public interface JourneyRouter {
    RoutingView build(Timetable timetable, Duration minimumTransfer);
}
