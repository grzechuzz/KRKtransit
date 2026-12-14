package pl.krktransit.stopevents;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.stopevents.support.DetectorFixtures.*;

import io.lettuce.core.RedisClient;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import pl.krktransit.stopevents.adapter.outbound.postgres.JdbcStopEventStore;
import pl.krktransit.stopevents.adapter.outbound.redis.RedisDetectorStateStore;
import pl.krktransit.stopevents.application.processing.ProcessObservationBatch;
import pl.krktransit.stopevents.application.processing.SourceBatch;
import pl.krktransit.stopevents.application.processing.StreamEntry;
import pl.krktransit.stopevents.bootstrap.MigrationCommand;
import pl.krktransit.stopevents.domain.event.EventKey;
import pl.krktransit.stopevents.domain.event.DetectionMethod;
import pl.krktransit.stopevents.domain.observation.VehicleObservation;
import pl.krktransit.stopevents.domain.state.TripKey;
import pl.krktransit.stopevents.domain.state.TripPin;
import pl.krktransit.stopevents.domain.state.SavedStop;
import pl.krktransit.stopevents.application.processing.StateChanges;
import pl.krktransit.stopevents.domain.state.VehicleKey;
import pl.krktransit.stopevents.support.InMemoryPorts;
import pl.krktransit.stopevents.support.OwnedPostgres;
import pl.krktransit.stopevents.support.OwnedRedis;
import pl.krktransit.stopevents.support.RecordedCorrectionCase;

@Testcontainers
class DetectorOrderingIT {
    private static final String CLEAR = "DELETE FROM stop_events.events";
    @Container
    private static final OwnedPostgres DATABASE = new OwnedPostgres();
    @Container
    private static final OwnedRedis REDIS = new OwnedRedis();
    private RedisClient client;
    private RedisDetectorStateStore state;
    private JdbcStopEventStore events;
    private ProcessObservationBatch process;
    private InMemoryPorts.Schedule schedule;
    private String prefix;
    private int cursor;
    private final VehicleKey vehicle = new VehicleKey(SOURCE, "KR123");

    @BeforeAll
    static void migrate() { MigrationCommand.migrate(DATABASE.dataSource()); }

    @BeforeEach
    void prepare() throws SQLException {
        var source = DATABASE.dataSource();
        try (var connection = source.getConnection(); var clear = connection.prepareStatement(CLEAR)) {
            clear.executeUpdate();
        }
        events = new JdbcStopEventStore(source);
        client = RedisClient.create(REDIS.ownedUrl());
        prefix = "krktransit:stop-events:test:" + UUID.randomUUID();
        schedule = new InMemoryPorts.Schedule();
        openProcessor();
    }

    @AfterEach
    void close() { state.close(); client.shutdown(); }

    @Test
    void delayedHistoryAndCurrentStateSurviveProcessorRestartAndReplay() {
        observe(3, 1, 125, 125);
        var current = state.vehicle(vehicle);
        observe(2, 1, 90, 300);
        assertThat(state.vehicle(vehicle)).isEqualTo(current);
        var stored = events.storedStops(Set.of(TRIP), DATE);
        assertThat(stored).containsOnlyKeys(new EventKey(TRIP, DATE, 2), new EventKey(TRIP, DATE, 3));
        assertThat(state.savedStops(new TripKey(SOURCE, TRIP), DATE)).isEqualTo(stored);
        state.close();
        openProcessor();
        observe(2, 1, 90, 301);
        assertThat(state.vehicle(vehicle)).isEqualTo(current);
        assertThat(events.storedStops(Set.of(TRIP), DATE)).isEqualTo(stored);
        assertThat(state.cursors(Set.of(SOURCE))).containsEntry(SOURCE, "3-0");
    }

    @Test
    void aLateContradictoryPredecessorCannotChangeSqlOrRedisHistory() {
        observe(3, 1, 125, 125);
        observe(3, 2, 150, 150);
        var current = state.vehicle(vehicle);
        var stored = events.storedStops(Set.of(TRIP), DATE);
        observe(2, 1, 140, 300);
        assertThat(events.storedStops(Set.of(TRIP), DATE)).isEqualTo(stored);
        assertThat(state.savedStops(new TripKey(SOURCE, TRIP), DATE)).isEqualTo(stored);
        assertThat(state.vehicle(vehicle)).isEqualTo(current);
    }

    @Test
    void sqlRecoveryProvidesTheSuccessorEvenWhenRedisHasNoSavedStops() {
        var successor = event(3, 5, BASE.plusSeconds(125));
        events.insert(List.of(successor));
        assertThat(state.savedStops(new TripKey(SOURCE, TRIP), DATE)).isEmpty();
        observe(2, 1, 140, 300);
        assertThat(events.storedStops(Set.of(TRIP), DATE)).containsOnlyKeys(successor.key());
        assertThat(state.savedStops(new TripKey(SOURCE, TRIP), DATE)).containsEntry(successor.key(), successor.savedStop());
        assertThat(state.cursors(Set.of(SOURCE))).containsEntry(SOURCE, "1-0");
    }

    @Test
    void recordedDecemberCorrectionReachesSqlAndRedisAndSurvivesRestart() throws IOException {
        replayRecordedCorrection("163-20261209", Map.of(18,
                new SavedStop(411, Instant.parse("2026-12-09T14:12:51Z"), DetectionMethod.STOPPED_AT)));
    }

    @Test
    void recordedNovemberCorrectionsReachSqlAndRedisAndSurviveRestart() throws IOException {
        replayRecordedCorrection("179-20261107", Map.of(
                14, new SavedStop(572, Instant.parse("2026-11-07T13:28:32Z"), DetectionMethod.STOPPED_AT),
                15, new SavedStop(577, Instant.parse("2026-11-07T13:29:37Z"), DetectionMethod.STOPPED_AT),
                16, new SavedStop(587, Instant.parse("2026-11-07T13:30:47Z"), DetectionMethod.STOPPED_AT)));
    }

    private void replayRecordedCorrection(String name, Map<Integer, SavedStop> expected) throws IOException {
        var recorded = RecordedCorrectionCase.load(name);
        schedule.trips.put(recorded.tripId(), recorded.context());
        var stored = events.insert(recorded.seededEvents());
        var trip = new TripKey(SOURCE, recorded.tripId());
        state.commit(new StateChanges(Map.of(new VehicleKey(SOURCE, recorded.plate()), recorded.vehicle()),
                Set.of(), Map.of(trip, new TripPin(HASH, recorded.vehicle().fetchedAt())), Map.of(),
                Set.of(), stored, Map.of(recorded.tripId(), SOURCE), Map.of()));
        process.process(List.of(recorded.batch()));
        var corrected = events.storedStops(Set.of(recorded.tripId()), recorded.date());
        expected.forEach((sequence, stop) -> assertThat(corrected)
                .containsEntry(new EventKey(recorded.tripId(), recorded.date(), sequence), stop));
        stored.forEach((key, stop) -> {
            if (!expected.containsKey(key.sequence())) assertThat(corrected).containsEntry(key, stop);
        });
        assertThat(state.savedStops(trip, recorded.date())).isEqualTo(corrected);
        state.close();
        openProcessor();
        process.process(List.of(recorded.batch()));
        assertThat(events.storedStops(Set.of(recorded.tripId()), recorded.date())).isEqualTo(corrected);
        assertThat(state.savedStops(trip, recorded.date())).isEqualTo(corrected);
    }

    private void openProcessor() {
        state = new RedisDetectorStateStore(() -> REDIS.connect(client), prefix, Duration.ofHours(3));
        process = new ProcessObservationBatch(state, events, schedule, Duration.ofHours(3));
    }

    private void observe(int sequence, int status, int timestamp, int fetched) {
        var observation = new VehicleObservation(SOURCE, BASE.plusSeconds(fetched), TRIP, "KR123", "vehicle",
                sequence, status, BASE.plusSeconds(timestamp));
        process.process(List.of(new SourceBatch(SOURCE, List.of(new StreamEntry(++cursor + "-0", observation)))));
    }
}
