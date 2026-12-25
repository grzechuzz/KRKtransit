package pl.krktransit.publicapi.application.quality;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import pl.krktransit.publicapi.application.ApiFailure;
import pl.krktransit.publicapi.application.schedule.ScheduleLookups;
import pl.krktransit.publicapi.application.schedule.TripStop;
import pl.krktransit.publicapi.application.schedule.TripStops;
import pl.krktransit.publicapi.application.upcoming.OperatorForecast;
import pl.krktransit.publicapi.application.upcoming.OperatorForecastSource;
import pl.krktransit.publicapi.application.upcoming.PredictedDelays;
import pl.krktransit.publicapi.application.upcoming.PredictionRequest;
import pl.krktransit.publicapi.application.upcoming.PredictionSource;
import pl.krktransit.publicapi.application.upcoming.ServiceCalendar;
import pl.krktransit.publicapi.application.upcoming.UpcomingSelection;
import pl.krktransit.publicapi.application.vehicles.LiveVehicle;
import pl.krktransit.publicapi.application.vehicles.LiveVehicles;
import pl.krktransit.publicapi.application.vehicles.PositionSnapshot;
import pl.krktransit.publicapi.application.vehicles.VehiclePosition;

public final class QualitySampler {
    private static final System.Logger LOG = System.getLogger(QualitySampler.class.getName());
    private static final String UNKNOWN_MODEL = "unknown";
    private static final int MAXIMUM_PAGES_PER_LINE = 10;
    private final LiveVehicles vehicles;
    private final PositionSnapshot positions;
    private final ScheduleLookups schedule;
    private final PredictionSource predictions;
    private final OperatorForecastSource forecasts;
    private final ArrivalEventSource arrivals;
    private final QualitySettings settings;
    private final Clock clock;
    private final UpcomingSelection selection = new UpcomingSelection();
    private final ServiceCalendar calendar = new ServiceCalendar();
    private final Map<String, EventCursor> cursors = new HashMap<>();
    private final PendingSamples pending;
    private final QualityWindow window = new QualityWindow();
    private String model = UNKNOWN_MODEL;
    private int rotation;
    private boolean arrivalsAvailable = true;

    public QualitySampler(LiveVehicles vehicles, PositionSnapshot positions, ScheduleLookups schedule,
                          PredictionSource predictions, OperatorForecastSource forecasts, ArrivalEventSource arrivals,
                          QualitySettings settings, Clock clock) {
        this.vehicles = vehicles;
        this.positions = positions;
        this.schedule = schedule;
        this.predictions = predictions;
        this.forecasts = forecasts;
        this.arrivals = arrivals;
        this.settings = settings;
        this.clock = clock;
        this.pending = new PendingSamples(settings.maximumPending(), settings.maximumAge());
        var start = EventCursor.from(clock.instant().minus(settings.lookback()));
        settings.lines().forEach(line -> cursors.put(line, start));
    }

    public synchronized void cycle() {
        settings.lines().forEach(this::readArrivals);
        window.expired(pending.expire(clock.instant()));
        sampleTrips();
    }

    public synchronized QualitySnapshot drain() { return window.drain(pending.size()); }

    private void readArrivals(String line) {
        try {
            readPages(line);
            arrivalsRecovered();
        } catch (ArrivalEventsUnavailable failure) {
            arrivalsFailed(failure);
        }
    }

    private void readPages(String line) {
        for (int page = 0; page < MAXIMUM_PAGES_PER_LINE; page++) {
            var read = arrivals.page(settings.cityId(), line, cursors.get(line));
            read.arrivals().forEach(arrival -> window.resolved(pending.resolve(arrival), arrival));
            cursors.put(line, read.next());
            if (!read.hasMore()) return;
        }
    }

    private void arrivalsRecovered() {
        if (arrivalsAvailable) return;
        arrivalsAvailable = true;
        LOG.log(System.Logger.Level.INFO, "Arrival events are available again for prediction quality");
    }

    private void arrivalsFailed(ArrivalEventsUnavailable failure) {
        if (!arrivalsAvailable) return;
        arrivalsAvailable = false;
        LOG.log(System.Logger.Level.WARNING, "Arrival events unavailable for prediction quality: {0}", failure.getMessage());
    }

    private void sampleTrips() {
        var trips = modelTrips();
        int budget = Math.min(settings.maximumTripsPerCycle(), trips.size());
        rotatedSelection(trips, budget).forEach(this::sampleTrip);
        window.skipped(trips.size() - budget);
    }

    private List<String> modelTrips() {
        return vehicles.current().stream().filter(vehicle -> settings.lines().contains(vehicle.lineNumber()))
                .map(LiveVehicle::tripId).distinct().sorted().toList();
    }

    private List<String> rotatedSelection(List<String> trips, int budget) {
        if (trips.isEmpty()) return List.of();
        int start = rotation % trips.size();
        rotation = start + budget;
        return IntStream.range(0, budget).mapToObj(offset -> trips.get((start + offset) % trips.size())).toList();
    }

    private void sampleTrip(String tripId) {
        var vehicle = positions.newestOnTrip(tripId);
        if (vehicle.isEmpty()) return;
        tripStops(tripId).ifPresent(trip -> sampleRows(vehicle.get(), trip));
    }

    private Optional<TripStops> tripStops(String tripId) {
        try {
            return Optional.of(schedule.tripStops(tripId));
        } catch (ApiFailure failure) {
            return Optional.empty();
        }
    }

    private void sampleRows(VehiclePosition vehicle, TripStops trip) {
        var selected = selection.select(vehicle, trip);
        if (!selected.inProgress()) return;
        var sampledAt = clock.instant();
        var delays = predictions.predict(PredictionRequest.forRows(vehicle, trip, selected.serviceDate(), selected.rows()));
        rememberModel(delays);
        var forecast = forecasts.forecast(vehicle.tripId());
        var rows = selected.rows();
        for (int index = 0; index < rows.size(); index++) {
            var scope = new SampleScope(model, trip.lineNumber(), index + 1);
            sampleRow(new Row(vehicle.tripId(), selected.serviceDate(), rows.get(index), trip, scope), sampledAt, delays, forecast);
        }
    }

    private void rememberModel(PredictedDelays delays) {
        if (delays.hasModelVersion()) model = delays.modelVersion();
    }

    private void sampleRow(Row row, Instant sampledAt, PredictedDelays delays, OperatorForecast forecast) {
        var target = new TargetKey(row.tripId(), row.serviceDate(), row.stop().sequence());
        if (pending.hasArrived(target)) return;
        var scheduled = calendar.plannedTime(row.serviceDate(), row.stop().arrivalSeconds());
        var modelArrival = delays.arrivalAt(row.stop(), scheduled);
        var operatorArrival = forecast.arrivalAt(row.stop(), row.trip().stops());
        window.covered(row.scope(), modelArrival.isPresent(), operatorArrival.isPresent());
        if (!QualityWindow.isPaired(modelArrival.isPresent(), operatorArrival.isPresent())) return;
        var sample = new Sample(target, sampledAt, row.scope(), modelArrival.get(), operatorArrival.get(), scheduled);
        if (!pending.add(sample)) window.dropped();
    }

    private record Row(String tripId, LocalDate serviceDate, TripStop stop, TripStops trip, SampleScope scope) {}
}
