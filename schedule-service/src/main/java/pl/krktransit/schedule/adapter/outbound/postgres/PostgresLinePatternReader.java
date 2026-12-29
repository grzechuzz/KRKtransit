package pl.krktransit.schedule.adapter.outbound.postgres;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import pl.krktransit.schedule.application.querying.ResponseBudget;
import pl.krktransit.schedule.domain.linepattern.LinePattern;
import pl.krktransit.schedule.domain.linepattern.LinePatterns;
import pl.krktransit.schedule.domain.linepattern.PatternStop;
import pl.krktransit.schedule.domain.linepattern.ScheduledTrip;
import pl.krktransit.schedule.domain.schedule.BoardingType;

final class PostgresLinePatternReader {
    private static final String CALLS_SQL = "WITH calls AS (SELECT t.trip_id, t.service_id, t.headsign, t.shape_id, "
            + "st.stop_sequence, st.stop_id, st.pickup_type, st.drop_off_type, st.arrival_seconds, st.departure_seconds, "
            + "row_number() OVER (PARTITION BY t.trip_id COLLATE \"C\" ORDER BY st.stop_sequence) = 1 AS starts_trip "
            + "FROM gtfs_schedule.trips t "
            + "JOIN gtfs_schedule.stop_times st ON st.version_key = t.version_key AND st.trip_id = t.trip_id "
            + "WHERE t.version_key = ? AND t.route_id = ? AND (? OR t.service_id = ANY (?))) ";
    private static final String CALLS_ORDER_SQL = "FROM calls ORDER BY calls.trip_id COLLATE \"C\", stop_sequence";
    private static final String LINE_CALLS_SQL = CALLS_SQL + "SELECT starts_trip, "
            + "CASE WHEN starts_trip THEN calls.trip_id END AS trip_id, CASE WHEN starts_trip THEN service_id END AS service_id, "
            + "CASE WHEN starts_trip THEN headsign END AS headsign, CASE WHEN starts_trip THEN shape_id END AS shape_id, "
            + "stop_sequence, stop_id, pickup_type, drop_off_type, arrival_seconds, departure_seconds " + CALLS_ORDER_SQL;
    private static final String LINE_CALL_SIZES_SQL = CALLS_SQL + "SELECT octet_length(stop_id) "
            + "+ CASE WHEN starts_trip THEN octet_length(calls.trip_id) + octet_length(service_id) "
            + "+ coalesce(octet_length(headsign), 0) + coalesce(octet_length(shape_id), 0) ELSE 0 END AS row_bytes "
            + CALLS_ORDER_SQL;

    private final Connection connection;
    private final long versionKey;
    private final ResponseBudget budget = new ResponseBudget();
    private final LinePatterns patterns = new LinePatterns();
    private final List<ScheduledTrip.Call> calls = new ArrayList<>();
    private TripRow trip;
    private long tripPatternBytes;
    private long countedPatternBytes;
    private long largestPatternBytes;

    PostgresLinePatternReader(Connection connection, long versionKey) {
        this.connection = connection;
        this.versionKey = versionKey;
    }

    List<LinePattern> read(String routeId, List<String> serviceIds) throws SQLException {
        budget.addText(routeId);
        BatchedQuery.forEachSized(connection, LINE_CALL_SIZES_SQL, LINE_CALLS_SQL,
                statement -> bind(statement, routeId, serviceIds), this::addRow);
        if (trip != null) finishTrip();
        return patterns.patterns();
    }

    private void bind(PreparedStatement statement, String routeId, List<String> serviceIds) throws SQLException {
        statement.setLong(1, versionKey);
        statement.setString(2, routeId);
        statement.setBoolean(3, serviceIds.isEmpty());
        statement.setArray(4, connection.createArrayOf("text", serviceIds.toArray()));
    }

    private void addRow(ResultSet rows) throws SQLException {
        if (rows.getBoolean("starts_trip")) {
            if (trip != null) finishTrip();
            startTrip(rows);
        }
        addCall(call(rows));
    }

    private void startTrip(ResultSet rows) throws SQLException {
        trip = new TripRow(rows.getString("trip_id"), rows.getString("service_id"), rows.getString("headsign"),
                rows.getString("shape_id"));
        budget.addText(trip.id());
        budget.addText(trip.serviceId());
        tripPatternBytes = ResponseBudget.textBytes(trip.headsign()) + ResponseBudget.textBytes(trip.shapeId());
        countedPatternBytes = 0;
    }

    private void addCall(ScheduledTrip.Call call) {
        calls.add(call);
        tripPatternBytes += stopBytes(call.stop());
        if (tripPatternBytes > largestPatternBytes) countPattern();
    }

    private ScheduledTrip.Call call(ResultSet rows) throws SQLException {
        int arrival = rows.getInt("arrival_seconds");
        budget.addNumber(arrival);
        var stop = new PatternStop(rows.getInt("stop_sequence"), rows.getString("stop_id"),
                BoardingType.of(rows.getInt("pickup_type")), BoardingType.of(rows.getInt("drop_off_type")));
        return new ScheduledTrip.Call(stop, arrival, rows.getInt("departure_seconds"));
    }

    private void finishTrip() {
        boolean newPattern = patterns.add(
                new ScheduledTrip(trip.id(), trip.serviceId(), trip.headsign(), trip.shapeId(), calls));
        if (newPattern) countPattern();
        largestPatternBytes = Math.max(largestPatternBytes, tripPatternBytes);
        calls.clear();
    }

    private void countPattern() {
        budget.addBytes(tripPatternBytes - countedPatternBytes);
        countedPatternBytes = tripPatternBytes;
    }

    private static int stopBytes(PatternStop stop) {
        return ResponseBudget.numberBytes(stop.sequence()) + ResponseBudget.textBytes(stop.stopId())
                + ResponseBudget.numberBytes(stop.pickup().code()) + ResponseBudget.numberBytes(stop.dropOff().code());
    }

    private record TripRow(String id, String serviceId, String headsign, String shapeId) {}
}
