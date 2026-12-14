package pl.krktransit.stopevents.application;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.stopevents.support.DetectorFixtures.*;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import pl.krktransit.stopevents.application.processing.ProcessObservationBatch;
import pl.krktransit.stopevents.domain.event.DetectionMethod;
import pl.krktransit.stopevents.domain.event.EventKey;
import pl.krktransit.stopevents.domain.state.TripKey;
import pl.krktransit.stopevents.domain.state.TripPin;
import pl.krktransit.stopevents.domain.state.VehicleKey;
import pl.krktransit.stopevents.support.InMemoryPorts;
import pl.krktransit.stopevents.support.RecordedCorrectionCase;

class RecordedStopCorrectionTest {
    private final InMemoryPorts.State state = new InMemoryPorts.State();
    private final InMemoryPorts.Events events = new InMemoryPorts.Events();

    @Test
    void december163ReplacesTheRecordedLasekMogilskiEstimate() throws IOException {
        var recorded = replay("163-20261209");
        var key = new EventKey(recorded.tripId(), recorded.date(), 18);
        var corrected = events.rows.get(key);
        assertThat(corrected.method()).isEqualTo(DetectionMethod.STOPPED_AT);
        assertThat(corrected.eventTime()).isEqualTo(Instant.parse("2026-12-09T14:12:51Z"));
        assertThat(corrected.delaySeconds()).isEqualTo(411);
        assertThat(corrected.estimated()).isFalse();
        assertThat(state.saved.get(key)).isEqualTo(corrected.savedStop());
        for (var original : recorded.seededEvents()) {
            if (original.sequence() != 18) assertThat(events.rows.get(original.key())).isEqualTo(original);
        }
    }

    @Test
    void november179ReplacesAllThreeRecordedEstimates() throws IOException {
        var recorded = replay("179-20261107");
        var expected = Map.of(14, Instant.parse("2026-11-07T13:28:32Z"),
                15, Instant.parse("2026-11-07T13:29:37Z"), 16, Instant.parse("2026-11-07T13:30:47Z"));
        expected.forEach((sequence, time) -> {
            var key = new EventKey(recorded.tripId(), recorded.date(), sequence);
            var corrected = events.rows.get(key);
            assertThat(corrected.method()).isEqualTo(DetectionMethod.STOPPED_AT);
            assertThat(corrected.eventTime()).isEqualTo(time);
            assertThat(corrected.estimated()).isFalse();
            assertThat(state.saved.get(key)).isEqualTo(corrected.savedStop());
        });
        for (var original : recorded.seededEvents()) {
            if (expected.containsKey(original.sequence())) continue;
            var key = original.key();
            assertThat(events.rows.get(key)).isEqualTo(original);
            assertThat(state.saved.get(key)).isEqualTo(original.savedStop());
        }
    }

    private RecordedCorrectionCase replay(String name) throws IOException {
        var recorded = RecordedCorrectionCase.load(name);
        var schedule = new InMemoryPorts.Schedule();
        schedule.trips.put(recorded.tripId(), recorded.context());
        recorded.seededEvents().forEach(event -> events.rows.put(event.key(), event));
        state.vehicles.put(new VehicleKey(SOURCE, recorded.plate()), recorded.vehicle());
        state.pins.put(new TripKey(SOURCE, recorded.tripId()), new TripPin(HASH, recorded.vehicle().fetchedAt()));
        new ProcessObservationBatch(state, events, schedule, Duration.ofHours(3)).process(List.of(recorded.batch()));
        return recorded;
    }
}
