package pl.krktransit.stopevents.adapter.outbound.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static pl.krktransit.stopevents.support.DetectorFixtures.BASE;

import com.google.protobuf.Timestamp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import pl.krktransit.stopevents.adapter.outbound.redis.proto.DetectorStateProto.SavedSnapshot;
import pl.krktransit.stopevents.application.port.StateIntegrityFailure;
import pl.krktransit.stopevents.domain.event.DetectionMethod;
import pl.krktransit.stopevents.domain.state.SavedStop;

class StateCodecTest {
    private final StateCodec codec = new StateCodec();

    @ParameterizedTest
    @EnumSource(DetectionMethod.class)
    void savedStopsPreserveTheDetectionMethod(DetectionMethod method) {
        var stop = new SavedStop(10, BASE, method);
        assertThat(codec.saved(codec.saved(stop))).isEqualTo(stop);
    }

    @Test
    void legacySnapshotsKeepTheMethodUnknownUntilSqlRecovery() {
        var legacy = SavedSnapshot.newBuilder().setDelaySeconds(10)
                .setEventTime(Timestamp.newBuilder().setSeconds(BASE.getEpochSecond())).build();
        var restored = codec.saved(legacy.toByteArray());
        assertThat(restored).isEqualTo(new SavedStop(10, BASE, null));
        assertThat(restored.methodKnown()).isFalse();
        assertThat(restored.sequenceEstimate()).isFalse();
    }

    @Test
    void unsupportedDetectionMethodsFailAsInvalidPrivateState() {
        var malformed = SavedSnapshot.newBuilder().setDelaySeconds(10).setDetectionMethod(99)
                .setEventTime(Timestamp.newBuilder().setSeconds(BASE.getEpochSecond())).build();
        assertThatThrownBy(() -> codec.saved(malformed.toByteArray())).isInstanceOf(StateIntegrityFailure.class);
    }
}
