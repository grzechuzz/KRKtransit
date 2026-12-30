package pl.krktransit.journeyplanner.application.search;

public record SearchLoad(int inFlight, int inFlightLimit, int queued, int queueLimit, SearchTotals totals) {
}
