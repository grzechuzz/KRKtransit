package pl.krktransit.journeyplanner.application.timetable;

import java.util.List;
import pl.krktransit.journeyplanner.domain.timetable.Trip;

public record TimetableSize(int trips, int stopTimes) {
    public static final TimetableSize NONE = new TimetableSize(0, 0);

    public TimetableSize {
        if (trips < 0 || stopTimes < 0) {
            throw new IllegalArgumentException("timetable size cannot be negative");
        }
    }

    static TimetableSize of(List<Trip> trips) {
        return new TimetableSize(trips.size(), trips.stream().mapToInt(trip -> trip.visits().size()).sum());
    }

    public TimetableSize plus(TimetableSize other) {
        return new TimetableSize(trips + other.trips, stopTimes + other.stopTimes);
    }
}
