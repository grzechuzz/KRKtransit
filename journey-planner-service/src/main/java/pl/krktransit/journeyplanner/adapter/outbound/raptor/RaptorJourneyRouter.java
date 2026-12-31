package pl.krktransit.journeyplanner.adapter.outbound.raptor;

import java.time.Duration;
import org.naviqore.raptor.router.RaptorRouter;
import pl.krktransit.journeyplanner.application.port.JourneyRouter;
import pl.krktransit.journeyplanner.application.port.RoutingView;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;

public final class RaptorJourneyRouter implements JourneyRouter {
    @Override
    public RoutingView build(Timetable timetable, Duration minimumTransfer) {
        NumberedTimetable numbered = new NumberedTimetable(timetable);
        ServiceDayMasks masks = new ServiceDayMasks(numbered);
        RaptorRouter router = RouterAssembly.assemble(numbered, masks, minimumTransfer);
        return new RaptorRoutingView(numbered, masks, router, minimumTransfer);
    }
}
