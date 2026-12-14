package pl.krktransit.stopevents.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static pl.krktransit.stopevents.support.DetectorFixtures.*;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import pl.krktransit.stopevents.application.processing.ProcessObservationBatch;
import pl.krktransit.stopevents.application.processing.SourceBatch;
import pl.krktransit.stopevents.application.processing.StreamEntry;
import pl.krktransit.stopevents.domain.event.DetectionMethod;
import pl.krktransit.stopevents.domain.event.StopEvent;
import pl.krktransit.stopevents.domain.observation.VehicleObservation;
import pl.krktransit.stopevents.domain.state.TripKey;
import pl.krktransit.stopevents.domain.state.SavedStop;
import pl.krktransit.stopevents.domain.state.TripPin;
import pl.krktransit.stopevents.domain.state.VehicleKey;
import pl.krktransit.stopevents.domain.state.VehicleState;
import pl.krktransit.stopevents.support.InMemoryPorts;

class DirectStopCorrectionTest {
    private final InMemoryPorts.State state = new InMemoryPorts.State();
    private final InMemoryPorts.Events events = new InMemoryPorts.Events();
    private final InMemoryPorts.Schedule schedule = new InMemoryPorts.Schedule();
    private final VehicleKey vehicle = new VehicleKey(SOURCE, "KR123");
    private ProcessObservationBatch process = processor();
    private int cursor;

    @Test
    void aLateDirectStopReplacesAnEstimateWithoutRewindingTheVehicle() {
        var estimate = event(2, 10, BASE.plusSeconds(70));
        events.rows.put(estimate.key(), estimate);
        var current = activate(3, 150);
        observe(vp(2, 1, 90));
        assertCorrected(estimate);
        assertThat(state.vehicles.get(vehicle)).isEqualTo(current);
    }

    @Test
    void aCurrentDirectStopReplacesAnEstimate() {
        var estimate = event(2, 10, BASE.plusSeconds(70));
        events.rows.put(estimate.key(), estimate);
        activate(2, 70);
        observe(vp(2, 1, 90));
        assertCorrected(estimate);
    }

    @Test
    void aDirectStopReplacesAnEstimateStagedEarlierInTheSameBatch() {
        activate(2, 0);
        state.forecasts.put(new TripKey(SOURCE, TRIP), forecasts());
        observe(vp(3, 2, 150), vp(2, 1, 90));
        assertCorrected(event(2, 10, BASE.plusSeconds(70)));
        assertThat(events.rows).hasSize(1);
    }

    @ParameterizedTest
    @EnumSource(value = DetectionMethod.class, names = {"STOPPED_AT", "TIMEOUT"})
    void directStopsDoNotReplaceOtherDetectionMethods(DetectionMethod method) {
        var stored = withMethod(event(2, 10, BASE.plusSeconds(70)), method);
        events.rows.put(stored.key(), stored);
        activate(3, 150);
        observe(vp(2, 1, 90));
        assertThat(events.rows.get(stored.key())).isEqualTo(stored);
        assertThat(state.saved.get(stored.key())).isEqualTo(stored.savedStop());
    }

    @Test
    void laterStoppedReportsDoNotMoveTheCorrectedArrival() {
        var estimate = event(2, 10, BASE.plusSeconds(70));
        events.rows.put(estimate.key(), estimate);
        activate(2, 70);
        observe(vp(2, 1, 90));
        var corrected = events.rows.get(estimate.key());
        observe(vp(2, 1, 100));
        assertThat(events.rows.get(estimate.key())).isEqualTo(corrected);
        assertCorrected(estimate);
    }

    @Test
    void correctionStillHasToFitBetweenConfirmedNeighbors() {
        var estimate = event(2, 10, BASE.plusSeconds(70));
        var successor = withMethod(event(3, 0, BASE.plusSeconds(120)), DetectionMethod.STOPPED_AT);
        events.rows.put(estimate.key(), estimate);
        events.rows.put(successor.key(), successor);
        activate(3, 150);
        observe(vp(2, 1, 140));
        assertThat(events.rows.get(estimate.key())).isEqualTo(estimate);
        assertThat(events.rows.get(successor.key())).isEqualTo(successor);
    }

    @Test
    void correctingAnArrivalDoesNotRewriteItsEstimatedSuccessor() {
        var estimate = event(2, 10, BASE.plusSeconds(70));
        var successor = event(3, -40, BASE.plusSeconds(80));
        events.rows.put(estimate.key(), estimate);
        events.rows.put(successor.key(), successor);
        activate(3, 150);
        observe(vp(2, 1, 90));
        assertCorrected(estimate);
        assertThat(events.rows.get(successor.key())).isEqualTo(successor);
        assertThat(state.saved.get(successor.key())).isEqualTo(successor.savedStop());
    }

    @Test
    void correctionSurvivesRestartWithAnEmptySavedCache() {
        var estimate = event(2, 10, BASE.plusSeconds(70));
        events.rows.put(estimate.key(), estimate);
        activate(3, 150);
        observe(vp(2, 1, 90));
        state.saved.clear();
        process = processor();
        observe(vp(2, 1, 100));
        assertCorrected(estimate);
    }

    @Test
    void legacyCacheForATripFirstSeenAfterStartupIsRecoveredFromSql() {
        observe(vp(1, 1, 0));
        var estimate = event(2, 10, BASE.plusSeconds(70));
        events.rows.put(estimate.key(), estimate);
        state.saved.put(estimate.key(), new SavedStop(10, BASE.plusSeconds(70), null));
        activate(3, 150);
        observe(vp(2, 1, 90));
        assertCorrected(estimate);
        assertThat(events.recoveryReads).hasSize(2);
    }

    @Test
    void legacyCacheDoesNotMakeAConfirmedStopReplaceable() {
        observe(vp(1, 1, 0));
        var stored = withMethod(event(2, 10, BASE.plusSeconds(70)), DetectionMethod.STOPPED_AT);
        events.rows.put(stored.key(), stored);
        state.saved.put(stored.key(), new SavedStop(10, BASE.plusSeconds(70), null));
        activate(3, 150);
        observe(vp(2, 1, 90));
        assertThat(events.rows.get(stored.key())).isEqualTo(stored);
        assertThat(state.saved.get(stored.key())).isEqualTo(stored.savedStop());
    }

    @Test
    void aCorrectionWithTheSameTimeStillChangesItsMethod() {
        var estimate = event(2, 30, BASE.plusSeconds(90));
        events.rows.put(estimate.key(), estimate);
        activate(3, 150);
        observe(vp(2, 1, 90));
        assertCorrected(estimate);
    }

    @Test
    void uncertainRedisCommitRecoversTheCorrectionWithoutChangingItsTime() {
        var estimate = event(2, 10, BASE.plusSeconds(70));
        events.rows.put(estimate.key(), estimate);
        activate(3, 150);
        state.failBeforeCommit = true;
        var batch = batch(vp(2, 1, 90));
        assertThatThrownBy(() -> process.process(List.of(batch)))
                .isInstanceOf(pl.krktransit.stopevents.application.port.StorageFailure.class);
        assertThat(events.rows.get(estimate.key()).method()).isEqualTo(DetectionMethod.STOPPED_AT);
        process.process(List.of(batch));
        assertCorrected(estimate);
        assertThat(state.positions.get(SOURCE)).isEqualTo("1-0");
    }

    @Test
    void uncertainSqlCommitRecoversTheCorrectionOnReplay() {
        var estimate = event(2, 10, BASE.plusSeconds(70));
        events.rows.put(estimate.key(), estimate);
        activate(3, 150);
        events.failAfterInsert = true;
        var batch = batch(vp(2, 1, 90));
        assertThatThrownBy(() -> process.process(List.of(batch)))
                .isInstanceOf(pl.krktransit.stopevents.application.port.StorageFailure.class);
        process.process(List.of(batch));
        assertCorrected(estimate);
    }

    private void assertCorrected(StopEvent estimate) {
        var stored = events.rows.get(estimate.key());
        assertThat(stored.method()).isEqualTo(DetectionMethod.STOPPED_AT);
        assertThat(stored.estimated()).isFalse();
        assertThat(stored.eventTime()).isEqualTo(BASE.plusSeconds(90));
        assertThat(stored.delaySeconds()).isEqualTo(30);
        assertThat(state.saved.get(estimate.key())).isEqualTo(stored.savedStop());
    }

    private VehicleState activate(int sequence, int timestamp) {
        var current = new VehicleState(TRIP, "KR123", sequence, BASE.plusSeconds(timestamp), BASE.plusSeconds(timestamp));
        state.vehicles.put(vehicle, current);
        state.pins.put(new TripKey(SOURCE, TRIP), new TripPin(HASH, BASE));
        return current;
    }

    private StopEvent withMethod(StopEvent event, DetectionMethod method) {
        return new StopEvent(event.source(), event.tripId(), event.serviceDate(), event.sequence(), event.stopId(),
                event.lineNumber(), event.stopName(), event.stopDescription(), event.directionId(), event.headsign(),
                event.plannedTime(), event.eventTime(), event.delaySeconds(), event.vehicleId(), event.licensePlate(),
                method, method != DetectionMethod.STOPPED_AT, event.staticHash(), event.maxSequence());
    }

    private ProcessObservationBatch processor() {
        return new ProcessObservationBatch(state, events, schedule, Duration.ofHours(3));
    }

    private void observe(VehicleObservation... observations) {
        process.process(List.of(batch(observations)));
    }

    private SourceBatch batch(VehicleObservation... observations) {
        return new SourceBatch(SOURCE, java.util.Arrays.stream(observations)
                .map(value -> new StreamEntry(++cursor + "-0", value)).toList());
    }
}
