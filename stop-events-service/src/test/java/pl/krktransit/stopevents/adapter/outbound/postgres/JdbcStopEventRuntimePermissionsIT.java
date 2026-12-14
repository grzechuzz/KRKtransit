package pl.krktransit.stopevents.adapter.outbound.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static pl.krktransit.stopevents.support.DetectorFixtures.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;
import pl.krktransit.stopevents.bootstrap.MigrationCommand;
import pl.krktransit.stopevents.domain.event.DetectionMethod;
import pl.krktransit.stopevents.domain.event.StopEvent;
import pl.krktransit.stopevents.support.OwnedPostgres;

@Testcontainers
class JdbcStopEventRuntimePermissionsIT {
    private static final String CREATE_SCHEMA = "CREATE SCHEMA gtfs_schedule";
    private static final String CREATE_HISTORY = "CREATE TABLE gtfs_schedule.flyway_schema_history (installed_rank integer)";
    private static final String CREATE_SCHEDULE_ROLE = "CREATE ROLE schedule_runtime";
    private static final String CREATE_STOP_ROLE = "CREATE ROLE stop_runtime LOGIN PASSWORD 'disposable-runtime-only'";
    private static final String DELETE_EVENTS = "DELETE FROM stop_events.events";
    private static final String READ_HISTORY = "SELECT * FROM stop_events.flyway_schema_history";
    private static final String CURRENT_ROLE = "SELECT current_user";
    @Container
    private static final OwnedPostgres DATABASE = new OwnedPostgres();
    private static DataSource runtime;

    @BeforeAll
    static void prepareProductionPermissions() throws SQLException, IOException, InterruptedException {
        var owner = DATABASE.dataSource();
        MigrationCommand.migrate(owner);
        for (var sql : List.of(CREATE_SCHEMA, CREATE_HISTORY, CREATE_SCHEDULE_ROLE, CREATE_STOP_ROLE)) execute(owner, sql);
        var grants = Path.of("docker", "postgres", "grants.sql");
        if (!Files.isRegularFile(grants)) grants = Path.of("..", "docker", "postgres", "grants.sql");
        assertThat(grants).isRegularFile();
        DATABASE.copyFileToContainer(MountableFile.forHostPath(grants.toAbsolutePath().toString()), "/tmp/grants.sql");
        var result = DATABASE.execInContainer("psql", "--no-psqlrc", "--username", DATABASE.getUsername(),
                "--dbname", DATABASE.getDatabaseName(), "--file", "/tmp/grants.sql");
        assertThat(result.getExitCode()).withFailMessage(result.getStderr()).isZero();
        var source = new PGSimpleDataSource();
        source.setURL(DATABASE.getJdbcUrl());
        source.setUser("stop_runtime");
        source.setPassword("disposable-runtime-only");
        runtime = source;
    }

    @Test
    void productionRuntimeRoleCanInsertConfirmAndReplayAnEstimatedStop() throws SQLException {
        try (var connection = runtime.getConnection(); var query = connection.prepareStatement(CURRENT_ROLE);
             var row = query.executeQuery()) {
            assertThat(row.next()).isTrue();
            assertThat(row.getString(1)).isEqualTo("stop_runtime");
        }
        var store = new JdbcStopEventStore(runtime);
        var estimate = event(2, 10, BASE.plusSeconds(70));
        assertThat(store.insert(List.of(estimate))).containsEntry(estimate.key(), estimate.savedStop());
        var corrected = new StopEvent(estimate.source(), estimate.tripId(), estimate.serviceDate(), estimate.sequence(),
                estimate.stopId(), estimate.lineNumber(), estimate.stopName(), estimate.stopDescription(),
                estimate.directionId(), estimate.headsign(), estimate.plannedTime(), BASE.plusSeconds(90), 30,
                estimate.vehicleId(), estimate.licensePlate(), DetectionMethod.STOPPED_AT, false,
                estimate.staticHash(), estimate.maxSequence());
        assertThat(store.insert(List.of(corrected))).containsEntry(corrected.key(), corrected.savedStop());
        assertThat(store.insert(List.of(corrected))).containsEntry(corrected.key(), corrected.savedStop());
        assertThat(store.storedStops(Set.of(TRIP), DATE)).containsOnlyKeys(corrected.key())
                .containsEntry(corrected.key(), corrected.savedStop());
    }

    @Test
    void productionRuntimeRoleCannotDeleteEventsOrReadMigrationHistory() {
        for (var sql : List.of(DELETE_EVENTS, READ_HISTORY)) {
            assertThatThrownBy(() -> execute(runtime, sql)).isInstanceOfSatisfying(SQLException.class,
                    failure -> assertThat(failure.getSQLState()).isEqualTo("42501"));
        }
    }

    private static void execute(DataSource source, String sql) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }
}
