package pl.krktransit.schedule.adapter.outbound.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;
import pl.krktransit.schedule.adapter.outbound.gtfscsv.StreamingGtfsParser;
import pl.krktransit.schedule.application.importing.OutdatedVersion;
import pl.krktransit.schedule.application.importing.PublicationOutcome;
import pl.krktransit.schedule.application.port.ScheduleWriter;
import pl.krktransit.schedule.application.querying.QueryCancellation;
import pl.krktransit.schedule.bootstrap.MigrationCommand;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.schedule.ProjectionState;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;
import pl.krktransit.schedule.support.GtfsFixtures;
import pl.krktransit.schedule.support.PreviousImageSchedule;
import pl.krktransit.schedule.support.SchedulePostgresContainer;

@Testcontainers
@Timeout(60)
class ScheduleRuntimePermissionsIT {
    private static final String RESET_SCHEDULE_SQL = "TRUNCATE TABLE gtfs_schedule.feeds CASCADE";
    private static final String OUTDATE_VERSIONS_SQL =
            "UPDATE gtfs_schedule.schedule_versions SET planner_format = 0, calendar_issue = NULL";
    private static final String CREATE_STOP_SCHEMA_SQL = "CREATE SCHEMA stop_events";
    private static final String CREATE_STOP_TABLE_SQL = "CREATE TABLE stop_events.events (id BIGINT)";
    private static final String CREATE_STOP_ROLE_SQL = "CREATE ROLE stop_runtime";
    private static final String CREATE_SCHEDULE_ROLE_SQL =
            "CREATE ROLE schedule_runtime LOGIN PASSWORD 'disposable-runtime-only'";
    private static final String CURRENT_ROLE_SQL = "SELECT current_user";
    private static final String INSERT_SERVICE_DAY_SQL =
            "INSERT INTO gtfs_schedule.service_days (version_key, service_id, service_date) VALUES (?, 'service', DATE '2026-10-17')";
    private static final String INSERT_SCHEDULE_DAY_SQL =
            "INSERT INTO gtfs_schedule.schedule_days (version_key, service_date, trips_count) VALUES (?, DATE '2026-10-17', 1)";
    private static final String UPDATE_SERVICE_DAY_SQL =
            "UPDATE gtfs_schedule.service_days SET service_date = DATE '2026-10-18' WHERE version_key = ?";
    private static final String UPDATE_SCHEDULE_DAY_SQL =
            "UPDATE gtfs_schedule.schedule_days SET trips_count = 2 WHERE version_key = ?";
    private static final String DELETE_SERVICE_DAY_SQL = "DELETE FROM gtfs_schedule.service_days WHERE version_key = ?";
    private static final String DELETE_SCHEDULE_DAY_SQL = "DELETE FROM gtfs_schedule.schedule_days WHERE version_key = ?";
    private static final String DAYS_SQL = """
            SELECT concat_ws('|', 'service', version_key, service_id, service_date) FROM gtfs_schedule.service_days
            UNION ALL
            SELECT concat_ws('|', 'schedule', version_key, service_date, trips_count) FROM gtfs_schedule.schedule_days
            ORDER BY 1
            """;
    private static final String VERSION_KEYS_SQL = "SELECT version_key::text FROM gtfs_schedule.schedule_versions";
    private static final String EFFECTIVE_PRIVILEGES_SQL = """
            SELECT c.relname || ':' || coalesce(string_agg(p.name, ',' ORDER BY p.name)
                FILTER (WHERE has_table_privilege('schedule_runtime', c.oid, p.name)), 'none')
            FROM pg_class c
            CROSS JOIN unnest(ARRAY['SELECT', 'INSERT', 'UPDATE', 'DELETE', 'TRUNCATE', 'REFERENCES', 'TRIGGER',
                'MAINTAIN', 'SELECT WITH GRANT OPTION', 'INSERT WITH GRANT OPTION', 'UPDATE WITH GRANT OPTION',
                'DELETE WITH GRANT OPTION']) AS p(name)
            WHERE c.relnamespace = 'gtfs_schedule'::regnamespace
                AND c.relname IN ('service_days', 'schedule_days', 'trips', 'stop_times', 'flyway_schema_history')
            GROUP BY c.relname ORDER BY c.relname
            """;
    private static final String ANALYZED_ROWS_SQL = """
            SELECT relname || ':' || reltuples::bigint FROM pg_class
            WHERE oid IN ('gtfs_schedule.trips'::regclass, 'gtfs_schedule.stop_times'::regclass) ORDER BY relname
            """;
    private static final String READ_HISTORY_SQL = "SELECT * FROM gtfs_schedule.flyway_schema_history";
    private static final String READ_STOP_EVENTS_SQL = "SELECT * FROM stop_events.events";
    private static final String CREATE_TABLE_SQL = "CREATE TABLE gtfs_schedule.unexpected (id BIGINT)";
    private static final String ALTER_TABLE_SQL = "ALTER TABLE gtfs_schedule.service_days ADD COLUMN unexpected BIGINT";
    private static final String TRUNCATE_TABLE_SQL = "TRUNCATE gtfs_schedule.service_days";
    private static final String DROP_TABLE_SQL = "DROP TABLE gtfs_schedule.schedule_days";
    private static final String INSUFFICIENT_PRIVILEGE_STATE = "42501";

    @Container
    private static final SchedulePostgresContainer POSTGRES = new SchedulePostgresContainer();
    private static final Instant NOW = Instant.parse("2026-10-17T12:00:00Z");
    private static final FeedId FEED = new FeedId("testcity", "bus");
    private static final ScheduleHash FIRST = new ScheduleHash("a".repeat(64));
    private static final ScheduleHash SECOND = new ScheduleHash("b".repeat(64));
    private static DataSource runtime;

    @BeforeAll
    static void prepareProductionPermissions() throws SQLException, IOException, InterruptedException {
        var owner = POSTGRES.dataSource();
        MigrationCommand.migrate(owner);
        for (var sql : List.of(CREATE_STOP_SCHEMA_SQL, CREATE_STOP_TABLE_SQL, CREATE_STOP_ROLE_SQL,
                CREATE_SCHEDULE_ROLE_SQL)) {
            execute(owner, sql);
        }
        applyProductionGrants();
        var source = new PGSimpleDataSource();
        source.setURL(POSTGRES.getJdbcUrl());
        source.setUser("schedule_runtime");
        source.setPassword("disposable-runtime-only");
        runtime = source;
    }

    @BeforeEach
    void resetOwnedDatabase() throws SQLException {
        execute(POSTGRES.dataSource(), RESET_SCHEDULE_SQL);
    }

    @Test
    void runtimeRoleWritesReadsAndCascadesBothTables() throws SQLException {
        assertThat(values(runtime, CURRENT_ROLE_SQL)).containsExactly("schedule_runtime");
        var schedule = new PreviousImageSchedule(runtime, CopyCsvEncoder::encode);
        long expired = schedule.publish(FEED, FIRST, rows(), NOW);
        long current = schedule.publish(FEED, SECOND, rows(), NOW);
        for (long version : List.of(expired, current)) {
            for (var sql : List.of(INSERT_SERVICE_DAY_SQL, INSERT_SCHEDULE_DAY_SQL,
                    UPDATE_SERVICE_DAY_SQL, UPDATE_SCHEDULE_DAY_SQL)) {
                assertThat(update(sql, version)).isEqualTo(1);
            }
        }
        assertThat(values(runtime, DAYS_SQL)).containsExactlyInAnyOrder(
                "service|" + expired + "|service|2026-10-18", "schedule|" + expired + "|2026-10-17|2",
                "service|" + current + "|service|2026-10-18", "schedule|" + current + "|2026-10-17|2");

        assertThat(schedule.purgeExpired(100, NOW.plus(Duration.ofHours(24)))).isPositive();

        assertThat(values(runtime, VERSION_KEYS_SQL)).containsExactly(Long.toString(current));
        assertThat(values(runtime, DAYS_SQL)).containsExactlyInAnyOrder(
                "service|" + current + "|service|2026-10-18", "schedule|" + current + "|2026-10-17|2");
        assertThat(update(DELETE_SERVICE_DAY_SQL, current)).isEqualTo(1);
        assertThat(update(DELETE_SCHEDULE_DAY_SQL, current)).isEqualTo(1);
        assertThat(values(runtime, DAYS_SQL)).isEmpty();
    }

    @Test
    void runtimeRoleGainsOnlyDataPrivileges() throws SQLException {
        assertThat(values(POSTGRES.dataSource(), EFFECTIVE_PRIVILEGES_SQL)).containsExactly(
                "flyway_schema_history:none", "schedule_days:DELETE,INSERT,MAINTAIN,SELECT,UPDATE",
                "service_days:DELETE,INSERT,MAINTAIN,SELECT,UPDATE",
                "stop_times:DELETE,INSERT,MAINTAIN,SELECT,UPDATE",
                "trips:DELETE,INSERT,MAINTAIN,SELECT,UPDATE");
        for (var sql : List.of(READ_HISTORY_SQL, READ_STOP_EVENTS_SQL, CREATE_TABLE_SQL, ALTER_TABLE_SQL,
                TRUNCATE_TABLE_SQL, DROP_TABLE_SQL)) {
            assertThatThrownBy(() -> execute(runtime, sql)).as(sql).isInstanceOfSatisfying(SQLException.class,
                    failure -> assertThat(failure.getSQLState()).isEqualTo(INSUFFICIENT_PRIVILEGE_STATE));
        }
    }

    @Test
    void runtimeRolePublishesRebuildsAndCleansThroughRealCode(@TempDir Path directory) throws Exception {
        byte[] content = GtfsFixtures.zip(GtfsFixtures.tablesWithCalendar("25:30:00"));
        Path zip = Files.write(directory.resolve("schedule.zip"), content);
        Consumer<ScheduleWriter> load = writer -> new StreamingGtfsParser(1024 * 1024).parse(FEED, zip, writer);
        var publication = publicationAt(NOW);
        publication.registerFeeds(List.of(FEED));

        assertThat(publication.publish(FEED, FIRST, load)).isEqualTo(PublicationOutcome.PUBLISHED);
        assertThat(publication.publish(FEED, SECOND, load)).isEqualTo(PublicationOutcome.PUBLISHED);
        assertThat(values(POSTGRES.dataSource(), ANALYZED_ROWS_SQL)).containsExactly("stop_times:6", "trips:2");
        execute(runtime, OUTDATE_VERSIONS_SQL);
        assertThat(publication.outdatedVersions()).extracting(OutdatedVersion::hash).containsExactly(SECOND, FIRST);
        for (var version : publication.outdatedVersions()) {
            assertThat(publication.rebuild(version, load)).isEqualTo(PublicationOutcome.REBUILT);
        }
        assertThat(publication.outdatedVersions()).isEmpty();
        assertThat(values(runtime, VERSION_KEYS_SQL)).hasSize(4);

        Instant expiry = NOW.plus(Duration.ofHours(24));
        assertThat(publicationAt(expiry).purgeExpired(100)).isPositive();

        assertThat(values(runtime, VERSION_KEYS_SQL)).hasSize(1);
        assertThat(values(runtime, DAYS_SQL)).hasSize(5 + 7);
        var reader = new PostgresScheduleReader(runtime, Clock.fixed(expiry, ZoneOffset.UTC));
        assertThat(reader.currentHash(FEED)).isEqualTo(SECOND);
        assertThat(reader.availableVersions(new QueryCancellation())).singleElement().satisfies(
                version -> assertThat(version.state()).isEqualTo(ProjectionState.READY));
        assertThat(reader.catalog(FEED, SECOND, new QueryCancellation()).services()).hasSize(1);
        assertThat(reader.linePatterns(FEED, SECOND, FEED.scope("R01"), List.of(), new QueryCancellation())).hasSize(1);
    }

    private static PostgresSchedulePublication publicationAt(Instant now) {
        return new PostgresSchedulePublication(runtime, Clock.fixed(now, ZoneOffset.UTC));
    }

    private static void applyProductionGrants() throws IOException, InterruptedException {
        var grants = Path.of("docker", "postgres", "grants.sql");
        if (!Files.isRegularFile(grants)) {
            grants = Path.of("..", "docker", "postgres", "grants.sql");
        }
        assertThat(grants).isRegularFile();
        POSTGRES.copyFileToContainer(MountableFile.forHostPath(grants.toAbsolutePath().toString()), "/tmp/grants.sql");
        var result = POSTGRES.execInContainer("psql", "--no-psqlrc", "--username", POSTGRES.getUsername(),
                "--dbname", POSTGRES.getDatabaseName(), "--file", "/tmp/grants.sql");
        assertThat(result.getExitCode()).withFailMessage(result.getStderr()).isZero();
    }

    private static PreviousImageSchedule.Rows rows() {
        return new PreviousImageSchedule.Rows(List.of(List.of("route", "L77")),
                List.of(List.of("stop", "Stop", "01", "Platform", 50.0, 19.0)),
                List.of(List.of("trip", "route", "service", 0, "Centrum", "shape")),
                List.of(List.of("trip", 1, "stop", 36_000, 36_000)), List.of(List.of("shape", 50.0, 19.0, 1)));
    }

    private static int update(String sql, long version) throws SQLException {
        try (var connection = runtime.getConnection(); var statement = connection.prepareStatement(sql)) {
            statement.setLong(1, version);
            return statement.executeUpdate();
        }
    }

    private static List<String> values(DataSource source, String sql) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(sql);
             var result = statement.executeQuery()) {
            var values = new ArrayList<String>();
            while (result.next()) {
                values.add(result.getString(1));
            }
            return values;
        }
    }

    private static void execute(DataSource source, String sql) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }
}
