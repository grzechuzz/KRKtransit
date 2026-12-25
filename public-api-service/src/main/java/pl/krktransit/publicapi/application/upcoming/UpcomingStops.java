package pl.krktransit.publicapi.application.upcoming;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import pl.krktransit.publicapi.application.ApiFailure;
import pl.krktransit.publicapi.application.schedule.ScheduleLookups;
import pl.krktransit.publicapi.application.schedule.TripStop;
import pl.krktransit.publicapi.application.schedule.TripStops;
import pl.krktransit.publicapi.application.vehicles.PositionSnapshot;
import pl.krktransit.publicapi.application.vehicles.VehiclePosition;

public final class UpcomingStops {
    private final PositionSnapshot positions;
    private final ScheduleLookups schedule;
    private final PredictionSource predictions;
    private final OperatorForecastSource forecasts;
    private final Set<String> modelLines;
    private final ArrivalTally tally;
    private final UpcomingSelection selection = new UpcomingSelection();
    private final ServiceCalendar calendar = new ServiceCalendar();

    public UpcomingStops(PositionSnapshot positions, ScheduleLookups schedule, PredictionSource predictions,
                         OperatorForecastSource forecasts, Set<String> modelLines, ArrivalTally tally) {
        this.positions = positions;
        this.schedule = schedule;
        this.predictions = predictions;
        this.forecasts = forecasts;
        this.modelLines = Set.copyOf(modelLines);
        this.tally = tally;
    }

    public UpcomingTrip forTrip(String tripId) {
        var vehicle = positions.newestOnTrip(tripId).orElseThrow(() -> new ApiFailure.NotFound("Vehicle on trip", tripId));
        return upcoming(vehicle, schedule.tripStops(tripId));
    }

    private UpcomingTrip upcoming(VehiclePosition vehicle, TripStops trip) {
        var selected = selection.select(vehicle, trip);
        if (!selected.inProgress()) return UpcomingTrip.withoutStops(vehicle.tripId(), selected.progress(), vehicle.timestamp());
        return new UpcomingTrip(vehicle.tripId(), TripProgress.IN_PROGRESS, vehicle.timestamp(),
                predictedRows(vehicle, trip, selected.serviceDate(), selected.rows()));
    }

    private List<UpcomingStop> predictedRows(VehiclePosition vehicle, TripStops trip, LocalDate date, List<TripStop> rows) {
        if (modelLines.contains(trip.lineNumber())) return withModel(vehicle, trip, date, rows);
        return withOperatorForecast(vehicle, trip, date, rows);
    }

    private List<UpcomingStop> withModel(VehiclePosition vehicle, TripStops trip, LocalDate date, List<TripStop> rows) {
        var delays = predictions.predict(PredictionRequest.forRows(vehicle, trip, date, rows));
        var upcoming = rows.stream().map(stop -> modelStop(stop, date, delays)).toList();
        upcoming.forEach(tally::modelRow);
        return upcoming;
    }

    private List<UpcomingStop> withOperatorForecast(VehiclePosition vehicle, TripStops trip, LocalDate date, List<TripStop> rows) {
        var forecast = forecasts.forecast(vehicle.tripId());
        var upcoming = rows.stream().map(stop -> operatorStop(stop, trip, date, forecast)).toList();
        upcoming.forEach(tally::operatorRow);
        return upcoming;
    }

    private UpcomingStop modelStop(TripStop stop, LocalDate date, PredictedDelays delays) {
        var scheduled = calendar.plannedTime(date, stop.arrivalSeconds());
        return delays.arrivalAt(stop, scheduled).map(arrival -> new UpcomingStop(stop, scheduled, arrival, ArrivalSource.ML))
                .orElseGet(() -> UpcomingStop.withoutPrediction(stop, scheduled));
    }

    private UpcomingStop operatorStop(TripStop stop, TripStops trip, LocalDate date, OperatorForecast forecast) {
        var scheduled = calendar.plannedTime(date, stop.arrivalSeconds());
        return forecast.arrivalAt(stop, trip.stops()).map(arrival -> new UpcomingStop(stop, scheduled, arrival, ArrivalSource.OPERATOR))
                .orElseGet(() -> UpcomingStop.withoutPrediction(stop, scheduled));
    }
}
