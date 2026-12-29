package pl.krktransit.schedule.domain.linepattern;

import java.util.List;

public record LinePattern(List<PatternStop> stops, String headsign, String shapeId, List<PatternTrip> trips) {
    public LinePattern {
        stops = List.copyOf(stops);
        trips = List.copyOf(trips);
    }
}
