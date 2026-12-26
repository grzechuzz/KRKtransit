package pl.krktransit.publicapi.application.upcoming;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import pl.krktransit.publicapi.application.schedule.TripStop;
import pl.krktransit.publicapi.application.schedule.TripStops;
import pl.krktransit.publicapi.application.vehicles.VehiclePosition;

public record PredictionRequest(String cityId, String tripId, LocalDate serviceDate, String lineNumber,
                                List<TripStop> stops, List<Integer> targetSequences, Instant positionTime) {
    public PredictionRequest {
        stops = List.copyOf(stops);
        targetSequences = List.copyOf(targetSequences);
    }

    public static PredictionRequest forRows(VehiclePosition vehicle, TripStops trip, LocalDate date, List<TripStop> rows) {
        return new PredictionRequest(vehicle.feed().cityId(), vehicle.tripId(), date, trip.lineNumber(), trip.stops(),
                rows.stream().map(TripStop::sequence).toList(), vehicle.timestamp());
    }

    public int maximumSequence() { return stops.getLast().sequence(); }
}
