package pl.krktransit.journeyplanner.application.timetable;

import pl.krktransit.journeyplanner.domain.timetable.VersionId;

public final class TimetableTooLarge extends RuntimeException {
    TimetableTooLarge(VersionId version, TimetableSize size) {
        super("timetable over the shared limit: feed=" + version.feed().name() + " hash=" + version.hash()
                + " trips=" + size.trips() + " stop_times=" + size.stopTimes());
    }
}
