package pl.krktransit.schedule.adapter.outbound.postgres;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import pl.krktransit.schedule.application.querying.ResponseBudget;
import pl.krktransit.schedule.application.querying.ResponseTooLarge;

final class BatchedQuery {
    private static final int BATCH_ROWS = 500;

    private BatchedQuery() {}

    static void forEach(Connection connection, String sql, Parameters parameters, RowReader reader) throws SQLException {
        try (var statement = prepare(connection, sql, parameters); var rows = statement.executeQuery()) {
            while (rows.next()) reader.read(rows);
        }
    }

    static void forEachSized(Connection connection, String rowSizesSql, String sql, Parameters parameters,
                             RowReader reader) throws SQLException {
        try (var sizesStatement = prepare(connection, rowSizesSql, parameters);
             var sizes = sizesStatement.executeQuery();
             var statement = prepare(connection, sql, parameters)) {
            int batchRows = nextBatchRows(sizes);
            statement.setFetchSize(batchRows);
            try (var rows = statement.executeQuery()) {
                while (batchRows > 0) {
                    readBatch(rows, batchRows, reader);
                    batchRows = nextBatchRows(sizes);
                    rows.setFetchSize(batchRows);
                }
            }
        }
    }

    private static PreparedStatement prepare(Connection connection, String sql, Parameters parameters)
            throws SQLException {
        var statement = connection.prepareStatement(sql);
        try {
            statement.setFetchSize(BATCH_ROWS);
            parameters.bind(statement);
            return statement;
        } catch (SQLException failure) {
            statement.close();
            throw failure;
        }
    }

    private static int nextBatchRows(ResultSet sizes) throws SQLException {
        int rows = 0;
        long bytes = 0;
        while (rows < BATCH_ROWS && bytes < ResponseBudget.MAX_BYTES && sizes.next()) {
            bytes += sizeWithinResponse(sizes);
            rows++;
        }
        return rows;
    }

    private static int sizeWithinResponse(ResultSet sizes) throws SQLException {
        int bytes = sizes.getInt("row_bytes");
        if (bytes > ResponseBudget.MAX_BYTES) throw new ResponseTooLarge(bytes);
        return bytes;
    }

    private static void readBatch(ResultSet rows, int batchRows, RowReader reader) throws SQLException {
        for (int row = 0; row < batchRows && rows.next(); row++) reader.read(rows);
    }

    interface Parameters {
        void bind(PreparedStatement statement) throws SQLException;
    }

    interface RowReader {
        void read(ResultSet rows) throws SQLException;
    }
}
