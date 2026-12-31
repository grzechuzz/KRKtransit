package pl.krktransit.schedule.adapter.outbound.postgres;

import java.sql.Connection;
import java.sql.SQLException;
import org.postgresql.PGConnection;
import pl.krktransit.schedule.application.querying.QueryCancellation;

final class CancellableRead implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(CancellableRead.class.getName());
    private static final long RETRY_MILLIS = 1_000;

    private final PGConnection connection;
    private final QueryCancellation.Registration registration;
    private boolean finished;

    CancellableRead(Connection connection, QueryCancellation cancellation) throws SQLException {
        this.connection = connection.unwrap(PGConnection.class);
        registration = cancellation.onCancel(() -> Thread.startVirtualThread(this::cancelUntilFinished));
    }

    @Override
    public synchronized void close() {
        finished = true;
        registration.close();
        notifyAll();
    }

    private synchronized void cancelUntilFinished() {
        try {
            while (!finished) {
                cancelRunningQuery();
                wait(RETRY_MILLIS);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void cancelRunningQuery() {
        try {
            connection.cancelQuery();
        } catch (SQLException failure) {
            LOG.log(System.Logger.Level.WARNING, "Failed to cancel schedule query", failure);
        }
    }
}
