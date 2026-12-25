package pl.krktransit.publicapi.application.upcoming;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalInt;
import java.util.stream.IntStream;
import pl.krktransit.publicapi.application.schedule.TripStop;
import pl.krktransit.publicapi.application.schedule.TripStops;
import pl.krktransit.publicapi.application.vehicles.StopProgress;
import pl.krktransit.publicapi.application.vehicles.VehiclePosition;
import pl.krktransit.publicapi.application.vehicles.VehicleStopStatus;

public final class UpcomingSelection {
    private static final int MAXIMUM_STOPS = 5;
    private final ServiceCalendar calendar = new ServiceCalendar();

    public Selected select(VehiclePosition vehicle, TripStops trip) {
        var stops = trip.stops();
        var reference = referenceIndex(vehicle, stops);
        if (reference.isEmpty()) return Selected.without(TripProgress.UNKNOWN);
        int first = firstUpcomingIndex(vehicle, reference.getAsInt());
        if (first >= stops.size()) return Selected.without(TripProgress.FINISHED);
        var date = calendar.serviceDate(vehicle.timestamp(), stops.get(reference.getAsInt()).arrivalSeconds());
        return new Selected(TripProgress.IN_PROGRESS, date, stops.subList(first, Math.min(first + MAXIMUM_STOPS, stops.size())));
    }

    private static OptionalInt referenceIndex(VehiclePosition vehicle, List<TripStop> stops) {
        var progress = vehicle.progress();
        if (progress.status() == VehicleStopStatus.UNRECOGNIZED) return OptionalInt.empty();
        if (progress.stopId() != null) return occurrenceOfStop(progress, stops);
        if (progress.sequence() == null) return OptionalInt.empty();
        return IntStream.range(0, stops.size()).filter(index -> stops.get(index).sequence() == progress.sequence()).findFirst();
    }

    private static OptionalInt occurrenceOfStop(StopProgress progress, List<TripStop> stops) {
        var occurrences = IntStream.range(0, stops.size()).filter(index -> stops.get(index).stopId().equals(progress.stopId()))
                .boxed().toList();
        if (occurrences.size() == 1) return OptionalInt.of(occurrences.getFirst());
        if (occurrences.isEmpty() || progress.sequence() == null) return OptionalInt.empty();
        Comparator<Integer> nearest = Comparator.comparingInt(index -> distance(stops.get(index), progress.sequence()));
        return occurrences.stream().min(nearest.thenComparing(index -> stops.get(index).sequence() < progress.sequence()))
                .map(OptionalInt::of).orElseThrow();
    }

    private static int distance(TripStop stop, int sequence) { return Math.abs(stop.sequence() - sequence); }

    private static int firstUpcomingIndex(VehiclePosition vehicle, int reference) {
        return vehicle.progress().status() == VehicleStopStatus.STOPPED_AT ? reference + 1 : reference;
    }

    public record Selected(TripProgress progress, LocalDate serviceDate, List<TripStop> rows) {
        public Selected { rows = List.copyOf(rows); }

        private static Selected without(TripProgress progress) { return new Selected(progress, null, List.of()); }

        public boolean inProgress() { return progress == TripProgress.IN_PROGRESS; }
    }
}
