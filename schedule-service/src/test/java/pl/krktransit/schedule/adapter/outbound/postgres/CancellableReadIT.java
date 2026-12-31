package pl.krktransit.schedule.adapter.outbound.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import pl.krktransit.schedule.application.querying.QueryCancellation;
import pl.krktransit.schedule.support.SchedulePostgresContainer;

@Testcontainers
@Timeout(60)
class CancellableReadIT {
    private static final String SLOW_ROWS_SQL = "SELECT pg_sleep(0.002) FROM generate_series(1, 100000)";
    private static final String LATE_QUERY_SQL = "SELECT pg_sleep(30)";
    private static final String QUERY_CANCELED_STATE = "57014";
    private static final int BATCH_ROWS = 500;

    @Container
    private static final SchedulePostgresContainer POSTGRES = new SchedulePostgresContainer();

    private final QueryCancellation cancellation = new QueryCancellation();

    @Test
    void cancellationStopsFetchingRowsAndLeavesTheConnectionUsable() throws SQLException {
        try (var connection = POSTGRES.dataSource().getConnection()) {
            connection.setAutoCommit(false);
            var rows = new AtomicInteger();

            assertCancelled(() -> {
                try (var running = new CancellableRead(connection, cancellation)) {
                    new BatchedQuery(connection, cancellation)
                            .forEach(SLOW_ROWS_SQL, statement -> {}, row -> cancelAfterFirstBatch(rows));
                }
            });

            assertThat(rows).hasValue(BATCH_ROWS);
            connection.rollback();
            assertUsable(connection);
        }
    }

    @Test
    void queryStartedAfterTheCancellationIsAlsoEnded() throws SQLException {
        try (var connection = POSTGRES.dataSource().getConnection()) {
            assertCancelled(() -> {
                try (var running = new CancellableRead(connection, cancellation);
                     var statement = connection.prepareStatement(LATE_QUERY_SQL)) {
                    cancellation.cancel();
                    statement.executeQuery();
                }
            });

            assertUsable(connection);
        }
    }

    @Test
    void cancellationAfterTheReadDoesNotTouchTheConnection() throws SQLException {
        try (var connection = POSTGRES.dataSource().getConnection()) {
            new CancellableRead(connection, cancellation).close();

            cancellation.cancel();

            assertUsable(connection);
        }
    }

    private void cancelAfterFirstBatch(AtomicInteger rows) {
        if (rows.incrementAndGet() == BATCH_ROWS) cancellation.cancel();
    }

    private static void assertCancelled(SqlAction action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(SQLException.class,
                failure -> assertThat(failure.getSQLState()).isEqualTo(QUERY_CANCELED_STATE));
    }

    private static void assertUsable(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT 1 FROM pg_sleep(1.5)");
             ResultSet result = statement.executeQuery()) {
            assertThat(result.next()).isTrue();
        }
    }

    private interface SqlAction {
        void run() throws SQLException;
    }
}
