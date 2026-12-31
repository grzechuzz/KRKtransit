package pl.krktransit.journeyplanner.application.timetable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;
import pl.krktransit.journeyplanner.domain.timetable.StopVisit;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.domain.timetable.Trip;

public final class StopAccess {
    private final Set<StopKey> boarding = new HashSet<>();
    private final Set<StopKey> alighting = new HashSet<>();

    private StopAccess() {
    }

    static StopAccess of(Timetable timetable) {
        StopAccess access = new StopAccess();
        for (Trip trip : timetable.trips()) {
            access.add(timetable, trip.visits());
        }
        return access;
    }

    public boolean boardingAllowed(StopKey stop) {
        return boarding.contains(stop);
    }

    public boolean alightingAllowed(StopKey stop) {
        return alighting.contains(stop);
    }

    private void add(Timetable timetable, List<StopVisit> visits) {
        for (int index = 0; index < visits.size(); index++) {
            StopVisit visit = visits.get(index);
            StopKey stop = timetable.keyOf(visit.stop());
            if (index < visits.size() - 1 && visit.boarding().allowed()) {
                boarding.add(stop);
            }
            if (index > 0 && visit.alighting().allowed()) {
                alighting.add(stop);
            }
        }
    }
}
