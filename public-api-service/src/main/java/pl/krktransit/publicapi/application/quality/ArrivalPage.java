package pl.krktransit.publicapi.application.quality;

import java.util.List;

public record ArrivalPage(List<ObservedArrival> arrivals, EventCursor next, boolean hasMore) {
    public ArrivalPage { arrivals = List.copyOf(arrivals); }
}
