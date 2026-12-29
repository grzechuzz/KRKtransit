package pl.krktransit.schedule.adapter.outbound.postgres;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import pl.krktransit.schedule.application.querying.ResponseBudget;
import pl.krktransit.schedule.application.querying.ScheduleCatalog;
import pl.krktransit.schedule.domain.schedule.Route;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;
import pl.krktransit.schedule.domain.schedule.Stop;

final class PostgresCatalogReader {
    private static final String LINES_SQL = "SELECT route_id, route_short_name, route_type "
            + "FROM gtfs_schedule.routes WHERE version_key = ? ORDER BY route_id COLLATE \"C\"";
    private static final String LINE_SIZES_SQL = "SELECT octet_length(route_id) + octet_length(route_short_name) "
            + "AS row_bytes FROM gtfs_schedule.routes WHERE version_key = ? ORDER BY route_id COLLATE \"C\"";
    private static final String STOPS_SQL = "SELECT stop_id, stop_name, stop_code, stop_desc, stop_lat, stop_lon "
            + "FROM gtfs_schedule.stops WHERE version_key = ? ORDER BY stop_id COLLATE \"C\"";
    private static final String STOP_SIZES_SQL = "SELECT octet_length(stop_id) + octet_length(stop_name) "
            + "+ coalesce(octet_length(stop_code), 0) + coalesce(octet_length(stop_desc), 0) AS row_bytes "
            + "FROM gtfs_schedule.stops WHERE version_key = ? ORDER BY stop_id COLLATE \"C\"";
    private static final String SERVICE_DAYS_SQL = "SELECT service_id, service_date FROM gtfs_schedule.service_days "
            + "WHERE version_key = ? ORDER BY service_id COLLATE \"C\", service_date";
    private static final String SERVICE_DAY_SIZES_SQL = "SELECT octet_length(service_id) AS row_bytes "
            + "FROM gtfs_schedule.service_days WHERE version_key = ? ORDER BY service_id COLLATE \"C\", service_date";

    private final Connection connection;
    private final long versionKey;
    private final ResponseBudget budget = new ResponseBudget();

    PostgresCatalogReader(Connection connection, long versionKey) {
        this.connection = connection;
        this.versionKey = versionKey;
    }

    ScheduleCatalog read(ScheduleHash hash) throws SQLException {
        budget.addText(hash.value());
        return new ScheduleCatalog(hash, lines(), stops(), services());
    }

    private List<Route> lines() throws SQLException {
        var lines = new ArrayList<Route>();
        forEachRow(LINE_SIZES_SQL, LINES_SQL, rows -> lines.add(line(rows)));
        return lines;
    }

    private Route line(ResultSet rows) throws SQLException {
        var line = new Route(rows.getString("route_id"), rows.getString("route_short_name"),
                rows.getObject("route_type", Integer.class));
        budget.addText(line.id());
        budget.addText(line.lineNumber());
        budget.addNumber(line.routeType());
        return line;
    }

    private List<Stop> stops() throws SQLException {
        var stops = new ArrayList<Stop>();
        forEachRow(STOP_SIZES_SQL, STOPS_SQL, rows -> stops.add(stop(rows)));
        return stops;
    }

    private Stop stop(ResultSet rows) throws SQLException {
        var stop = new Stop(rows.getString("stop_id"), rows.getString("stop_name"), rows.getString("stop_code"),
                rows.getString("stop_desc"), rows.getObject("stop_lat", Double.class),
                rows.getObject("stop_lon", Double.class));
        budget.addText(stop.id());
        budget.addText(stop.name());
        budget.addText(stop.code());
        budget.addText(stop.description());
        budget.addDecimal(stop.latitude());
        budget.addDecimal(stop.longitude());
        return stop;
    }

    private List<ScheduleCatalog.Service> services() throws SQLException {
        var dates = new LinkedHashMap<String, List<LocalDate>>();
        forEachRow(SERVICE_DAY_SIZES_SQL, SERVICE_DAYS_SQL,
                rows -> dates.computeIfAbsent(rows.getString("service_id"), this::newService).add(serviceDate(rows)));
        return dates.entrySet().stream()
                .map(service -> new ScheduleCatalog.Service(service.getKey(), service.getValue())).toList();
    }

    private List<LocalDate> newService(String serviceId) {
        budget.addText(serviceId);
        return new ArrayList<>();
    }

    private LocalDate serviceDate(ResultSet rows) throws SQLException {
        var date = rows.getObject("service_date", LocalDate.class);
        budget.addDate(date);
        return date;
    }

    private void forEachRow(String rowSizesSql, String sql, BatchedQuery.RowReader reader) throws SQLException {
        BatchedQuery.forEachSized(connection, rowSizesSql, sql,
                statement -> statement.setLong(1, versionKey), reader);
    }
}
