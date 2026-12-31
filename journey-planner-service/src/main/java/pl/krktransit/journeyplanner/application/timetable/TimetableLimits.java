package pl.krktransit.journeyplanner.application.timetable;

public record TimetableLimits(int trips, int stopTimes) {
    public static final TimetableLimits STANDARD = new TimetableLimits(200_000, 4_000_000);

    public TimetableLimits {
        if (trips < 1 || stopTimes < 1) {
            throw new IllegalArgumentException("timetable limits must be positive");
        }
    }

    boolean allow(TimetableSize size) {
        return size.trips() <= trips && size.stopTimes() <= stopTimes;
    }
}
