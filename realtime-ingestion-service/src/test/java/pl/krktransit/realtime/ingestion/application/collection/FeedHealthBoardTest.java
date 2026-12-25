package pl.krktransit.realtime.ingestion.application.collection;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import pl.krktransit.realtime.ingestion.domain.observation.ObservationOrigin;
import pl.krktransit.realtime.ingestion.domain.observation.RealtimeObservation;
import pl.krktransit.realtime.ingestion.domain.observation.VehicleObservation;
import pl.krktransit.realtime.ingestion.domain.source.Endpoint;
import pl.krktransit.realtime.ingestion.support.Endpoints;

class FeedHealthBoardTest {
    private static final Endpoint ENDPOINT = Endpoints.vehiclePositions(Endpoints.MPK_BUS);
    private static final Instant NOW = Instant.parse("2026-12-25T12:00:00Z");
    private final FeedHealthBoard board = new FeedHealthBoard(List.of(ENDPOINT), Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void countsPollOutcomesRejectionsAndAdmittedObservationsPerFeed() {
        board.record(ENDPOINT, PollResult.admitted(feed(List.of(vehicle(NOW.getEpochSecond())),
                Map.of(EntityRejection.MISSING_TIMESTAMP, 2))), 0);
        board.record(ENDPOINT, PollResult.unchanged(), 0);
        board.record(ENDPOINT, PollResult.decodeFailed(new DecodeFailure("header missing")), 1);

        var snapshot = board.drain().getFirst();

        assertThat(snapshot.polls()).containsEntry(PollResult.Outcome.ADMITTED, 1L)
                .containsEntry(PollResult.Outcome.UNCHANGED, 1L)
                .containsEntry(PollResult.Outcome.DECODE_FAILED, 1L)
                .containsEntry(PollResult.Outcome.FETCH_FAILED, 0L);
        assertThat(snapshot.rejections()).containsEntry(EntityRejection.MISSING_TIMESTAMP, 2L);
        assertThat(snapshot.observations()).isEqualTo(1);
        assertThat(snapshot.consecutiveFailures()).isEqualTo(1);
    }

    @Test
    void drainingResetsCountersButKeepsLastKnownState() {
        board.record(ENDPOINT, PollResult.admitted(feed(List.of(vehicle(NOW.getEpochSecond() - 10)), Map.of())), 0);
        board.drain();

        var snapshot = board.drain().getFirst();

        assertThat(snapshot.polls().values()).containsOnly(0L);
        assertThat(snapshot.observations()).isZero();
        assertThat(snapshot.lastAdmit()).isEqualTo(NOW);
        assertThat(snapshot.freshness()).hasValueSatisfying(freshness ->
                assertThat(freshness.newestEntityTimestamp()).isEqualTo(NOW.getEpochSecond() - 10));
    }

    @Test
    void overflowIsCountedSeparatelyAndDoesNotRefreshTheLastAdmission() {
        board.record(ENDPOINT, PollResult.overflow(feed(List.of(vehicle(NOW.getEpochSecond())), Map.of())), 0);

        var snapshot = board.drain().getFirst();

        assertThat(snapshot.polls()).containsEntry(PollResult.Outcome.OVERFLOW, 1L);
        assertThat(snapshot.observations()).isZero();
        assertThat(snapshot.freshness()).isPresent();
    }

    @Test
    void freshnessCountsEntitiesOlderThanTwoMinutesBeforeTheFetchAsStale() {
        long fetched = Endpoints.FETCHED_AT.getEpochSecond();
        var freshness = FeedFreshness.of(List.of(vehicle(fetched - 10), vehicle(fetched - 121), vehicle(null)))
                .orElseThrow();

        assertThat(freshness.timedEntities()).isEqualTo(2);
        assertThat(freshness.staleEntities()).isEqualTo(1);
        assertThat(freshness.staleRatio()).hasValue(0.5);
        assertThat(freshness.newestEntityTimestamp()).isEqualTo(fetched - 10);
        assertThat(freshness.headerTimestamp()).isEqualTo(Endpoints.origin(Endpoints.MPK_BUS).feedTimestamp());
    }

    @Test
    void freshnessIsUnknownWithoutObservations() {
        assertThat(FeedFreshness.of(List.of())).isEmpty();
    }

    private static DecodedFeed feed(List<RealtimeObservation> observations, Map<EntityRejection, Integer> rejections) {
        return new DecodedFeed(observations, rejections);
    }

    private static VehicleObservation vehicle(Long timestamp) {
        ObservationOrigin origin = Endpoints.origin(Endpoints.MPK_BUS);
        return new VehicleObservation(origin, "trip", "vehicle", "KR 1", null, null, null, null, timestamp);
    }
}
