package pl.krktransit.schedule.adapter.outbound.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import pl.krktransit.schedule.bootstrap.MigrationCommand;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;
import pl.krktransit.schedule.support.PreviousImageSchedule;
import pl.krktransit.schedule.support.SchedulePostgresContainer;

@Testcontainers
@Timeout(60)
class PlannerProjectionMigrationIT {
    private static final String DROP_SCHEMA_SQL = "DROP SCHEMA IF EXISTS gtfs_schedule CASCADE";
    private static final String COLUMNS_SQL = "SELECT table_name || '.' || column_name FROM information_schema.columns "
            + "WHERE table_schema = 'gtfs_schedule' ORDER BY 1";
    private static final String APPLIED_MIGRATIONS_SQL =
            "SELECT version || ':' || success FROM gtfs_schedule.flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank";
    private static final String PLANNER_DEFAULTS_SQL = """
            SELECT concat_ws('|', v.zip_hash, v.planner_format, coalesce(v.calendar_issue, 'none'),
                coalesce(r.route_type::text, 'none'), st.stop_sequence, st.pickup_type, st.drop_off_type)
            FROM gtfs_schedule.schedule_versions v
            JOIN gtfs_schedule.routes r ON r.version_key = v.version_key
            JOIN gtfs_schedule.stop_times st ON st.version_key = v.version_key
            ORDER BY v.version_key, st.stop_sequence
            """;
    private static final String PLANNER_DAYS_SQL = "SELECT service_date::text FROM gtfs_schedule.service_days "
            + "UNION ALL SELECT service_date::text FROM gtfs_schedule.schedule_days";
    private static final String LOCK_TIMEOUT_STATE = "55P03";
    private static final List<String> PROJECTION_COLUMNS = List.of(
            "routes.route_type", "schedule_days.service_date", "schedule_days.trips_count", "schedule_days.version_key",
            "schedule_versions.calendar_issue", "schedule_versions.planner_format", "service_days.service_date",
            "service_days.service_id", "service_days.version_key", "stop_times.drop_off_type", "stop_times.pickup_type");

    @Container
    private static final SchedulePostgresContainer POSTGRES = new SchedulePostgresContainer();
    private static final Instant NOW = Instant.parse("2026-10-17T12:00:00Z");
    private static final FeedId FEED = new FeedId("testcity", "bus");
    private static final ScheduleHash FIRST = new ScheduleHash("a".repeat(64));
    private static final ScheduleHash SECOND = new ScheduleHash("b".repeat(64));
    private static final List<?> FIRST_STOP = List.of("trip", 1, "a", 36_000, 36_000);
    private static final List<?> SECOND_STOP = List.of("trip", 2, "b", 36_060, 36_060);

    private DataSource source;
    private PreviousImageSchedule previousImage;

    @BeforeEach
    void createPreviousSchema() throws SQLException {
        source = POSTGRES.dataSource();
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(DROP_SCHEMA_SQL)) {
            statement.execute();
        }
        PreviousImageSchedule.createSchema(source);
        previousImage = new PreviousImageSchedule(source, CopyCsvEncoder::encode);
    }

    @Test
    void upgradesExistingVersionsWithDefaults() throws SQLException {
        previousImage.publish(FEED, FIRST, rows(List.of(FIRST_STOP, SECOND_STOP)), NOW);
        previousImage.publish(FEED, SECOND, rows(List.of(FIRST_STOP)), NOW);
        var columns = values(COLUMNS_SQL);
        var line = previousImage.readLine("L77", () -> {});

        MigrationCommand.migrate(source);

        assertUpgradedFrom(columns);
        assertThat(values(PLANNER_DEFAULTS_SQL)).containsExactly(FIRST.value() + "|0|none|none|1|0|0",
                FIRST.value() + "|0|none|none|2|0|0", SECOND.value() + "|0|none|none|1|0|0");
        assertThat(values(PLANNER_DAYS_SQL)).isEmpty();
        assertThat(line).isNotEmpty();
        assertThat(previousImage.readLine("L77", () -> {})).isEqualTo(line);
    }

    @Test
    void rollsBackDuringAnImportAndSucceedsWhenRepeated() throws Exception {
        var columns = values(COLUMNS_SQL);
        var paused = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Iterable<List<?>> pausedStopTimes = () -> Stream.<List<?>>of(FIRST_STOP, SECOND_STOP).peek(row -> {
            if (row == SECOND_STOP) {
                pause(paused, release);
            }
        }).iterator();

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var running = executor.submit(() -> previousImage.publish(FEED, FIRST, rows(pausedStopTimes), NOW));
            try {
                assertThat(paused.await(10, TimeUnit.SECONDS)).isTrue();
                assertMigrationRollsBackAt("ALTER TABLE gtfs_schedule.schedule_versions", columns);
            } finally {
                release.countDown();
            }
            assertThat(running.get(20, TimeUnit.SECONDS)).isPositive();
        }

        MigrationCommand.migrate(source);

        assertUpgradedFrom(columns);
        assertThat(values(PLANNER_DEFAULTS_SQL)).containsExactly(FIRST.value() + "|0|none|none|1|0|0",
                FIRST.value() + "|0|none|none|2|0|0");
    }

    @Test
    void rollsBackDuringALongLineReadAndSucceedsWhenRepeated() throws Exception {
        previousImage.publish(FEED, FIRST, rows(List.of(FIRST_STOP, SECOND_STOP)), NOW);
        var line = previousImage.readLine("L77", () -> {});
        var columns = values(COLUMNS_SQL);
        var paused = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var running = executor.submit(() -> previousImage.readLine("L77", () -> pause(paused, release)));
            try {
                assertThat(paused.await(10, TimeUnit.SECONDS)).isTrue();
                assertMigrationRollsBackAt("ALTER TABLE gtfs_schedule.routes", columns);
            } finally {
                release.countDown();
            }
            assertThat(running.get(20, TimeUnit.SECONDS)).isNotEmpty().isEqualTo(line);
        }

        MigrationCommand.migrate(source);

        assertUpgradedFrom(columns);
    }

    private void assertMigrationRollsBackAt(String blockedStatement, List<String> columns)
            throws SQLException, IOException {
        long blockedLine = scriptLine(blockedStatement);
        assertThatThrownBy(() -> MigrationCommand.migrate(source)).isInstanceOf(FlywayException.class)
                .hasMessageContaining("V3__planner_projection.sql")
                .hasMessageMatching("(?s).*\\RLine +: " + blockedLine + "\\R.*")
                .rootCause().isInstanceOfSatisfying(SQLException.class,
                        failure -> assertThat(failure.getSQLState()).isEqualTo(LOCK_TIMEOUT_STATE));
        assertThat(values(COLUMNS_SQL)).isEqualTo(columns);
        assertThat(values(APPLIED_MIGRATIONS_SQL)).containsExactly("1:true", "2:true");
    }

    private static long scriptLine(String statement) throws IOException {
        try (var script = MigrationCommand.class.getResourceAsStream("/db/schedule/V3__planner_projection.sql")) {
            var lines = new String(script.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
            assertThat(lines).containsOnlyOnce(statement);
            return lines.indexOf(statement) + 1L;
        }
    }

    private void assertUpgradedFrom(List<String> columns) throws SQLException {
        var added = new ArrayList<>(values(COLUMNS_SQL));
        assertThat(added).containsAll(columns);
        added.removeAll(columns);
        assertThat(added).containsExactlyInAnyOrderElementsOf(PROJECTION_COLUMNS);
        assertThat(values(APPLIED_MIGRATIONS_SQL)).containsExactly("1:true", "2:true", "3:true");
    }

    private List<String> values(String sql) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(sql);
             var result = statement.executeQuery()) {
            var values = new ArrayList<String>();
            while (result.next()) {
                values.add(result.getString(1));
            }
            return values;
        }
    }

    private static PreviousImageSchedule.Rows rows(Iterable<List<?>> stopTimes) {
        return new PreviousImageSchedule.Rows(List.of(List.of("route", "L77")),
                List.of(Arrays.asList("a", "A", null, null, 50.0, 19.0), Arrays.asList("b", "B", null, null, 50.1, 19.1)),
                List.of(List.of("trip", "route", "service", 0, "Centrum", "shape")), stopTimes,
                List.of(List.of("shape", 50.0, 19.0, 1), List.of("shape", 50.1, 19.1, 2)));
    }

    private static void pause(CountDownLatch paused, CountDownLatch release) {
        paused.countDown();
        try {
            if (!release.await(20, TimeUnit.SECONDS)) {
                throw new AssertionError("Test did not release the blocked transaction");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Test transaction interrupted", interrupted);
        }
    }
}
