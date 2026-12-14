package pl.krktransit.stopevents.support;

import static pl.krktransit.stopevents.support.DetectorFixtures.HASH;
import static pl.krktransit.stopevents.support.DetectorFixtures.SOURCE;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;
import pl.krktransit.stopevents.application.processing.SourceBatch;
import pl.krktransit.stopevents.application.processing.StreamEntry;
import pl.krktransit.stopevents.domain.event.DetectionMethod;
import pl.krktransit.stopevents.domain.event.StopEvent;
import pl.krktransit.stopevents.domain.observation.VehicleObservation;
import pl.krktransit.stopevents.domain.schedule.ScheduledStop;
import pl.krktransit.stopevents.domain.schedule.TripContext;
import pl.krktransit.stopevents.domain.state.VehicleState;

public record RecordedCorrectionCase(String tripId, String serviceDate, String plate, String lineNumber,
                                     String headsign, int maxSequence, int initialSequence, String initialTimestamp,
                                     String initialFetchedAt, List<RecordedStop> stops,
                                     List<RecordedPosition> observations) {
    public static RecordedCorrectionCase load(String name) throws IOException {
        try (var input = RecordedCorrectionCase.class.getResourceAsStream("/corrections/" + name + ".json")) {
            if (input == null) throw new AssertionError("Missing recorded correction case " + name);
            return JsonMapper.builder().build().readValue(input, RecordedCorrectionCase.class);
        }
    }

    public LocalDate date() { return LocalDate.parse(serviceDate); }

    public TripContext context() {
        return new TripContext(HASH, tripId, lineNumber, 0, headsign, maxSequence,
                stops.stream().map(stop -> new ScheduledStop(stop.sequence(), stop.stopId(), stop.name(),
                        stop.description(), arrivalSeconds(stop.plannedTime()))).toList());
    }

    public VehicleState vehicle() {
        return new VehicleState(tripId, plate, initialSequence, Instant.parse(initialTimestamp), Instant.parse(initialFetchedAt));
    }

    public List<StopEvent> seededEvents() {
        return stops.stream().filter(RecordedStop::seeded).map(stop -> {
            var planned = Instant.parse(stop.plannedTime());
            var time = Instant.parse(stop.eventTime());
            var method = DetectionMethod.fromCode(stop.method());
            return new StopEvent(SOURCE, tripId, date(), stop.sequence(), stop.stopId(), lineNumber, stop.name(),
                    stop.description(), 0, headsign, planned, time, (int) Duration.between(planned, time).toSeconds(),
                    null, plate, method, method != DetectionMethod.STOPPED_AT, HASH, maxSequence);
        }).toList();
    }

    public SourceBatch batch() {
        var entries = java.util.stream.IntStream.range(0, observations.size()).mapToObj(index -> {
            var position = observations.get(index);
            var observation = new VehicleObservation(SOURCE, Instant.parse(position.fetchedAt()), tripId, plate,
                    null, position.sequence(), position.status(), Instant.parse(position.timestamp()));
            return new StreamEntry((index + 1) + "-0", observation);
        }).toList();
        return new SourceBatch(SOURCE, entries);
    }

    private int arrivalSeconds(String plannedTime) {
        var midnight = date().atStartOfDay(ZoneId.of("Europe/Warsaw")).toInstant();
        return (int) Duration.between(midnight, Instant.parse(plannedTime)).toSeconds();
    }

    public record RecordedStop(int sequence, String stopId, String name, String description, String plannedTime,
                               String eventTime, int method, boolean seeded) {}
    public record RecordedPosition(int sequence, Integer status, String timestamp, String fetchedAt) {}
}
