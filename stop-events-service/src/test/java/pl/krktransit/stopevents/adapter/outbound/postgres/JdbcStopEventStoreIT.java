package pl.krktransit.stopevents.adapter.outbound.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static pl.krktransit.stopevents.support.DetectorFixtures.*;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.testcontainers.junit.jupiter.*;
import pl.krktransit.stopevents.application.port.StoredStopConflict;
import pl.krktransit.stopevents.bootstrap.MigrationCommand;
import pl.krktransit.stopevents.domain.event.*;
import pl.krktransit.stopevents.domain.lineevents.LineEventsQuery;
import pl.krktransit.stopevents.support.OwnedPostgres;

@Testcontainers
class JdbcStopEventStoreIT {
    private static final String CLEAR = "DELETE FROM stop_events.events";
    private static final String COUNT = "SELECT count(*) FROM stop_events.events";
    private static final String PARTITION = "SELECT tableoid::regclass::text FROM stop_events.events";
    private static final String BLANK_HEADSIGN = "UPDATE stop_events.events SET headsign = '  '";
    private static final String NULL_DIRECTION = "UPDATE stop_events.events SET direction_id = NULL";
    private static final String READ_EVENT = """
            SELECT id, created_at, detection_method, is_estimated FROM stop_events.events
            WHERE trip_id = ? AND service_date = ? AND stop_sequence = ?
            """;
    @Container
    private static final OwnedPostgres DATABASE = new OwnedPostgres();
    private DataSource source;
    private JdbcStopEventStore store;

    @BeforeAll
    static void migrate() { MigrationCommand.migrate(DATABASE.dataSource()); }

    @BeforeEach
    void prepare() throws SQLException {
        source = DATABASE.dataSource();
        store = new JdbcStopEventStore(source);
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(CLEAR)) {
            statement.executeUpdate();
        }
    }

    @Test
    void insertsGeneratedDelayAndDeduplicatesOnThePartitionedUniqueKey() {
        var event = event(2, -1, BASE.plusSeconds(60));
        assertThat(store.insert(List.of(event)).get(event.key())).isEqualTo(event.savedStop());
        assertThat(store.insert(List.of(event)).get(event.key())).isEqualTo(event.savedStop());
        assertThat(count()).isEqualTo(1);
        assertThat(store.storedStops(Set.of(TRIP), DATE)).containsEntry(event.key(), event.savedStop());
    }

    @Test
    void differingConflictRollsBackAllNewRowsInTheTransaction() {
        var original = event(2, 600, BASE.plusSeconds(60));
        store.insert(List.of(original));
        assertThatThrownBy(() -> store.insert(List.of(event(3, 0, BASE.plusSeconds(120)), event(2, 0, BASE.plusSeconds(60)))))
                .isInstanceOf(StoredStopConflict.class);
        assertThat(count()).isEqualTo(1);
        assertThat(store.storedStops(Set.of(TRIP), DATE)).containsOnlyKeys(original.key());
    }

    @Test
    void directObservationUpdatesTheEstimateAndPublishesTheCorrectionUnderTheSameId() throws SQLException {
        var estimate = event(2, 10, BASE.plusSeconds(70));
        store.insert(List.of(estimate));
        var before = snapshot(estimate);
        var corrected = withMethod(event(2, 30, BASE.plusSeconds(90)), DetectionMethod.STOPPED_AT);
        assertThat(store.insert(List.of(corrected))).containsEntry(corrected.key(), corrected.savedStop());
        var after = snapshot(corrected);
        assertThat(count()).isEqualTo(1);
        assertThat(after.id()).isEqualTo(before.id());
        assertThat(after.createdAt()).isAfter(before.createdAt());
        assertThat(after.method()).isEqualTo(1);
        assertThat(after.estimated()).isFalse();
        var reader = new JdbcLineEventsReader(source);
        var page = reader.read(new LineEventsQuery("krakow", "111", before.createdAt(), OptionalLong.of(before.id()), 10));
        assertThat(page.events()).singleElement().satisfies(event -> {
            assertThat(event.id()).isEqualTo(before.id());
            assertThat(event.eventTime()).isEqualTo(corrected.eventTime());
            assertThat(event.method()).isEqualTo(DetectionMethod.STOPPED_AT);
            assertThat(event.estimated()).isFalse();
        });
        assertThat(store.storedStops(Set.of(TRIP), DATE)).containsEntry(corrected.key(), corrected.savedStop());
        store.insert(List.of(corrected));
        assertThat(snapshot(corrected)).isEqualTo(after);
    }

    @ParameterizedTest
    @EnumSource(value = DetectionMethod.class, names = {"STOPPED_AT", "TIMEOUT"})
    void directObservationCannotOverwriteOtherMethods(DetectionMethod method) throws SQLException {
        var original = withMethod(event(2, 10, BASE.plusSeconds(70)), method);
        store.insert(List.of(original));
        var before = snapshot(original);
        var direct = withMethod(event(2, 30, BASE.plusSeconds(90)), DetectionMethod.STOPPED_AT);
        assertThatThrownBy(() -> store.insert(List.of(direct))).isInstanceOf(StoredStopConflict.class);
        assertThat(snapshot(original)).isEqualTo(before);
        assertThat(store.storedStops(Set.of(TRIP), DATE)).containsEntry(original.key(), original.savedStop());
    }

    @Test
    void estimatesCannotDowngradeADirectObservationEvenAtTheSameTime() {
        var estimate = event(2, 10, BASE.plusSeconds(70));
        var direct = withMethod(estimate, DetectionMethod.STOPPED_AT);
        store.insert(List.of(direct));
        assertThatThrownBy(() -> store.insert(List.of(estimate))).isInstanceOf(StoredStopConflict.class);
        assertThat(store.storedStops(Set.of(TRIP), DATE)).containsEntry(direct.key(), direct.savedStop());
    }

    @Test
    void anUnrelatedConflictRollsBackACorrectionInTheSameTransaction() throws SQLException {
        var estimate = event(2, 10, BASE.plusSeconds(70));
        var successor = withMethod(event(3, 5, BASE.plusSeconds(125)), DetectionMethod.STOPPED_AT);
        store.insert(List.of(estimate, successor));
        var before = snapshot(estimate);
        var correction = withMethod(event(2, 30, BASE.plusSeconds(90)), DetectionMethod.STOPPED_AT);
        assertThatThrownBy(() -> store.insert(List.of(correction, event(3, 10, BASE.plusSeconds(130)))))
                .isInstanceOf(StoredStopConflict.class);
        assertThat(store.storedStops(Set.of(TRIP), DATE))
                .containsEntry(estimate.key(), estimate.savedStop()).containsEntry(successor.key(), successor.savedStop());
        assertThat(snapshot(estimate)).isEqualTo(before);
    }

    @Test
    void aBatchCanInsertAnEstimateAndThenCorrectItWithoutCreatingADuplicate() {
        var estimate = event(2, 10, BASE.plusSeconds(70));
        var correction = withMethod(event(2, 30, BASE.plusSeconds(90)), DetectionMethod.STOPPED_AT);
        assertThat(store.insert(List.of(estimate, correction))).containsOnlyKeys(correction.key())
                .containsEntry(correction.key(), correction.savedStop());
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void recoveryIgnoresServiceDatesBeforeTheRequestedStart() {
        var current = event(2, 0, BASE.plusSeconds(60));
        var older = new StopEvent(SOURCE, TRIP, DATE.minusDays(2), 2, SOURCE.scope("B"), "111", "B", null, 0, "End",
                BASE, BASE, 0, null, "KR123", DetectionMethod.STOPPED_AT, false, HASH, 4);
        store.insert(List.of(current, older));
        assertThat(store.storedStops(Set.of(TRIP), DATE.minusDays(1))).containsOnlyKeys(current.key());
    }

    @Test
    void generatedDelayTruncatesNegativeFractionsTowardsZero() {
        var event = new StopEvent(SOURCE, TRIP, DATE, 1, SOURCE.scope("A"), "111", "A", null, 0, "End", BASE,
                BASE.minusNanos(500_000_000), 0, null, "KR123", DetectionMethod.STOPPED_AT, false, HASH, 4);
        assertThat(store.insert(List.of(event)).get(event.key()).delaySeconds()).isZero();
    }

    @Test
    void defaultPartitionAcceptsEventsBeyondTheCreatedHorizon() throws SQLException {
        var event = new StopEvent(SOURCE, TRIP, LocalDate.of(2035, 1, 1), 1, SOURCE.scope("A"), "111", "A", null,
                0, "End", BASE, BASE, 0, null, "KR123", DetectionMethod.STOPPED_AT, false, HASH, 4);
        store.insert(List.of(event));
        try (var connection = source.getConnection(); var query = connection.prepareStatement(PARTITION);
             var row = query.executeQuery()) {
            assertThat(row.next()).isTrue();
            assertThat(row.getString(1)).isEqualTo("stop_events.events_default");
        }
    }

    @Test
    void completenessIsAlsoEnforcedByTheSchema() {
        store.insert(List.of(event(1, 0, BASE)));
        assertThatThrownBy(() -> update(BLANK_HEADSIGN)).isInstanceOf(SQLException.class);
        assertThatThrownBy(() -> update(NULL_DIRECTION)).isInstanceOf(SQLException.class);
    }

    private void update(String sql) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
        }
    }

    private StopEvent withMethod(StopEvent event, DetectionMethod method) {
        return new StopEvent(event.source(), event.tripId(), event.serviceDate(), event.sequence(), event.stopId(),
                event.lineNumber(), event.stopName(), event.stopDescription(), event.directionId(), event.headsign(),
                event.plannedTime(), event.eventTime(), event.delaySeconds(), event.vehicleId(), event.licensePlate(),
                method, method != DetectionMethod.STOPPED_AT, event.staticHash(), event.maxSequence());
    }

    private Snapshot snapshot(StopEvent event) throws SQLException {
        try (var connection = source.getConnection(); var query = connection.prepareStatement(READ_EVENT)) {
            query.setString(1, event.tripId());
            query.setObject(2, event.serviceDate());
            query.setInt(3, event.sequence());
            try (var row = query.executeQuery()) {
                assertThat(row.next()).isTrue();
                return new Snapshot(row.getLong("id"), row.getObject("created_at", OffsetDateTime.class).toInstant(),
                        row.getInt("detection_method"), row.getBoolean("is_estimated"));
            }
        }
    }

    private record Snapshot(long id, Instant createdAt, int method, boolean estimated) {}

    private long count() {
        try (var connection = source.getConnection(); var query = connection.prepareStatement(COUNT);
             var row = query.executeQuery()) {
            row.next();
            return row.getLong(1);
        } catch (SQLException failure) { throw new AssertionError(failure); }
    }
}
