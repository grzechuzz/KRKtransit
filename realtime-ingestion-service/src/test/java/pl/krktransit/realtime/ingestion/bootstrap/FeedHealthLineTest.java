package pl.krktransit.realtime.ingestion.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import pl.krktransit.realtime.ingestion.application.collection.EntityRejection;
import pl.krktransit.realtime.ingestion.application.collection.FeedFreshness;
import pl.krktransit.realtime.ingestion.application.collection.FeedHealthSnapshot;
import pl.krktransit.realtime.ingestion.application.collection.PollResult;
import pl.krktransit.realtime.ingestion.support.Endpoints;

class FeedHealthLineTest {
    private static final Instant NOW = Instant.parse("2026-12-25T12:00:00Z");

    @Test
    void formatsMinuteCountersAndAgesAsKeyValuePairs() {
        var snapshot = snapshot(Optional.of(new FeedFreshness(NOW.getEpochSecond() - 7, NOW.getEpochSecond() - 9, 4, 1)));

        assertThat(FeedHealthLine.format(snapshot, NOW)).isEqualTo("event=feed_health feed=krakow:mpk-bus/VEHICLE_POSITIONS"
                + " admitted_1m=14 unchanged_1m=0 overflow_1m=0 fetch_failed_1m=1 decode_failed_1m=0"
                + " observations_1m=700 rejected_missing_vehicle_identity_1m=0 rejected_missing_timestamp_1m=3"
                + " rejected_missing_trip_id_1m=0 rejected_no_usable_stop_updates_1m=0 consecutive_failures=0"
                + " loop_age_s=2 last_admit_age_s=4 header_age_s=7 newest_entity_age_s=9 stale_ratio=0.250");
    }

    @Test
    void leavesOutFreshnessThatIsNotKnown() {
        assertThat(FeedHealthLine.format(snapshot(Optional.empty()), NOW))
                .endsWith("last_admit_age_s=4")
                .doesNotContain("header_age_s", "newest_entity_age_s", "stale_ratio");
    }

    private static FeedHealthSnapshot snapshot(Optional<FeedFreshness> freshness) {
        return new FeedHealthSnapshot(Endpoints.vehiclePositions(Endpoints.MPK_BUS),
                Map.of(PollResult.Outcome.ADMITTED, 14L, PollResult.Outcome.FETCH_FAILED, 1L),
                Map.of(EntityRejection.MISSING_TIMESTAMP, 3L), 700, NOW.minusSeconds(2), NOW.minusSeconds(4), 0,
                freshness);
    }
}
