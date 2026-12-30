package pl.krktransit.journeyplanner.application.search;

public record SearchTotals(long searches, long withoutRoute, long failed, long timedOut, long refusedAsBusy,
                           ComputeTimes computeTimes, long scheduleLegs) {
    public record ComputeTimes(long within100Millis, long within300Millis, long withinSecond, long overSecond) {
    }
}
