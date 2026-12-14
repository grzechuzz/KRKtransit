package pl.krktransit.stopevents.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.stopevents.support.DetectorFixtures.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import pl.krktransit.stopevents.domain.detection.EventValidator;
import pl.krktransit.stopevents.domain.event.DetectionMethod;
import pl.krktransit.stopevents.domain.event.EventKey;
import pl.krktransit.stopevents.domain.event.StopEvent;
import pl.krktransit.stopevents.domain.state.SavedStop;
import pl.krktransit.stopevents.domain.state.SavedStops;

class DirectCorrectionValidationTest {
    private final EventValidator validator = new EventValidator();

    @Test
    void estimatedNeighborsCannotRejectACorrectionByTimeOrDelayDrop() {
        var saved = saved(Map.of(1, new SavedStop(1000, BASE.plusSeconds(150), DetectionMethod.SEQ_JUMP),
                2, new SavedStop(10, BASE.plusSeconds(70), DetectionMethod.SEQ_JUMP),
                3, new SavedStop(-100, BASE.plusSeconds(80), DetectionMethod.SEQ_JUMP)));
        var correction = direct(2, 500, 90);
        assertThat(validator.validate(List.of(correction), saved)).containsExactly(correction);
    }

    @ParameterizedTest
    @EnumSource(value = DetectionMethod.class, names = {"STOPPED_AT", "TIMEOUT"})
    void aCorrectionMustStillFollowAnEarlierNonSequenceEstimateBeyondTheImmediateNeighbor(DetectionMethod method) {
        var saved = saved(Map.of(1, new SavedStop(0, BASE.plusSeconds(120), method),
                2, new SavedStop(0, BASE.plusSeconds(60), DetectionMethod.SEQ_JUMP),
                3, new SavedStop(0, BASE.plusSeconds(70), DetectionMethod.SEQ_JUMP)));
        assertThat(validator.validate(List.of(direct(3, 0, 90)), saved)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = DetectionMethod.class, names = {"STOPPED_AT", "TIMEOUT"})
    void aCorrectionMustStillPrecedeALaterNonSequenceEstimateBeyondSeveralEstimatedStops(DetectionMethod method) {
        var saved = saved(Map.of(1, new SavedStop(0, BASE, DetectionMethod.SEQ_JUMP),
                2, new SavedStop(0, BASE.plusSeconds(60), DetectionMethod.SEQ_JUMP),
                3, new SavedStop(0, BASE.plusSeconds(90), DetectionMethod.SEQ_JUMP),
                4, new SavedStop(0, BASE.plusSeconds(120), method)));
        assertThat(validator.validate(List.of(direct(1, 0, 120)), saved)).isEmpty();
        assertThat(validator.validate(List.of(direct(1, 0, 121)), saved)).isEmpty();
        assertThat(validator.validate(List.of(direct(1, 0, 119)), saved)).hasSize(1);
    }

    @ParameterizedTest
    @EnumSource(value = DetectionMethod.class, names = {"STOPPED_AT", "TIMEOUT"})
    void adjacentNonSequenceEstimatesStillEnforceTheInclusiveDelayDropLimit(DetectionMethod method) {
        var saved = saved(Map.of(1, new SavedStop(200, BASE, method),
                2, new SavedStop(0, BASE.plusSeconds(60), DetectionMethod.SEQ_JUMP),
                3, new SavedStop(20, BASE.plusSeconds(180), method)));
        assertThat(validator.validate(List.of(direct(2, 19, 90)), saved)).isEmpty();
        assertThat(validator.validate(List.of(direct(2, 20, 90)), saved)).hasSize(1);
        assertThat(validator.validate(List.of(direct(2, 200, 90)), saved)).hasSize(1);
        assertThat(validator.validate(List.of(direct(2, 201, 90)), saved)).isEmpty();
    }

    @Test
    void skippingAnEstimatedNeighborDoesNotExtendTheDelayDropLimitAcrossMissingStops() {
        var saved = saved(Map.of(1, new SavedStop(500, BASE, DetectionMethod.STOPPED_AT),
                2, new SavedStop(500, BASE.plusSeconds(60), DetectionMethod.SEQ_JUMP),
                3, new SavedStop(0, BASE.plusSeconds(120), DetectionMethod.SEQ_JUMP)));
        assertThat(validator.validate(List.of(direct(3, 0, 120)), saved)).hasSize(1);
    }

    @Test
    void aDirectObservationWithoutAnExistingEstimateStillUsesOrdinaryValidation() {
        var saved = saved(Map.of(3, new SavedStop(0, BASE.plusSeconds(80), DetectionMethod.SEQ_JUMP)));
        assertThat(validator.validate(List.of(direct(2, 0, 90)), saved)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = DetectionMethod.class, names = {"SEQ_JUMP", "TIMEOUT"})
    void estimatedCandidatesCannotBypassAConfirmedNeighbor(DetectionMethod method) {
        var saved = saved(Map.of(1, new SavedStop(500, BASE, DetectionMethod.STOPPED_AT)));
        var candidate = withMethod(event(2, 0, BASE.plusSeconds(60)), method);
        assertThat(validator.validate(List.of(candidate), saved)).isEmpty();
        var chronologicallyWrong = withMethod(event(2, 500, BASE), method);
        assertThat(validator.validate(List.of(chronologicallyWrong), saved)).isEmpty();
    }

    @Test
    void aCorrectionImmediatelyConstrainsEstimatesLaterInTheSameBatch() {
        var saved = saved(Map.of(2, new SavedStop(0, BASE.plusSeconds(60), DetectionMethod.SEQ_JUMP)));
        var correction = direct(2, 0, 90);
        var estimate = event(3, 0, BASE.plusSeconds(80));
        assertThat(validator.validate(List.of(correction, estimate), saved)).containsExactly(correction);
    }

    @Test
    void aCorrectionStillHasToMeetTheAbsoluteDelayLimits() {
        var saved = saved(Map.of(2, new SavedStop(0, BASE.plusSeconds(60), DetectionMethod.SEQ_JUMP)));
        assertThat(validator.validate(List.of(direct(2, -181, 90)), saved)).isEmpty();
        assertThat(validator.validate(List.of(direct(2, 10801, 90)), saved)).isEmpty();
        assertThat(validator.validate(List.of(direct(2, -180, 90)), saved)).hasSize(1);
        assertThat(validator.validate(List.of(direct(2, 10800, 90)), saved)).hasSize(1);
    }

    private SavedStops saved(Map<Integer, SavedStop> stops) {
        var values = new java.util.HashMap<EventKey, SavedStop>();
        stops.forEach((sequence, stop) -> values.put(new EventKey(TRIP, DATE, sequence), stop));
        return new SavedStops(values);
    }

    private StopEvent direct(int sequence, int delay, int seconds) {
        return withMethod(event(sequence, delay, BASE.plusSeconds(seconds)), DetectionMethod.STOPPED_AT);
    }

    private StopEvent withMethod(StopEvent event, DetectionMethod method) {
        return new StopEvent(event.source(), event.tripId(), event.serviceDate(), event.sequence(), event.stopId(),
                event.lineNumber(), event.stopName(), event.stopDescription(), event.directionId(), event.headsign(),
                event.plannedTime(), event.eventTime(), event.delaySeconds(), event.vehicleId(), event.licensePlate(),
                method, method != DetectionMethod.STOPPED_AT, event.staticHash(), event.maxSequence());
    }
}
