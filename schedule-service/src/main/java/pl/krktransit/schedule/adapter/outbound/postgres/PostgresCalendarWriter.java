package pl.krktransit.schedule.adapter.outbound.postgres;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import org.postgresql.copy.CopyManager;
import pl.krktransit.schedule.domain.schedule.CalendarIssue;
import pl.krktransit.schedule.domain.schedule.ScheduleCalendar;

final class PostgresCalendarWriter {
    private static final String COPY_SERVICE_DAYS_SQL = "COPY gtfs_schedule.service_days "
            + "(version_key, service_id, service_date) FROM STDIN WITH (FORMAT CSV)";
    private static final String FILL_SCHEDULE_DAYS_SQL = "WITH service_trips AS ("
            + "SELECT service_id, count(*) AS trips_count FROM gtfs_schedule.trips "
            + "WHERE version_key = ? GROUP BY service_id), "
            + "day_trips AS (SELECT sd.service_date, sum(st.trips_count) AS trips_count "
            + "FROM gtfs_schedule.service_days sd JOIN service_trips st ON st.service_id = sd.service_id "
            + "WHERE sd.version_key = ? GROUP BY sd.service_date) "
            + "INSERT INTO gtfs_schedule.schedule_days (version_key, service_date, trips_count) "
            + "SELECT ?, covered.service_date, coalesce(dt.trips_count, 0) "
            + "FROM (SELECT CAST(? AS DATE) + day AS service_date FROM generate_series(0, ?) AS day) covered "
            + "LEFT JOIN day_trips dt ON dt.service_date = covered.service_date";
    private static final String COUNT_UNKNOWN_SERVICE_TRIPS_SQL = "SELECT count(*) FROM gtfs_schedule.trips t "
            + "WHERE t.version_key = ? AND NOT EXISTS "
            + "(SELECT 1 FROM unnest(?) AS known (service_id) WHERE known.service_id = t.service_id)";

    record WrittenCalendar(CalendarIssue issue, long unknownServiceTrips) {}

    private final Connection connection;
    private final CopyManager manager;
    private final long versionKey;

    PostgresCalendarWriter(Connection connection, CopyManager manager, long versionKey) {
        this.connection = connection;
        this.manager = manager;
        this.versionKey = versionKey;
    }

    WrittenCalendar write(ScheduleCalendar calendar) {
        return switch (calendar) {
            case ScheduleCalendar.Unavailable unavailable -> new WrittenCalendar(unavailable.issue(), 0);
            case ScheduleCalendar.Available available -> writeDays(available);
        };
    }

    private WrittenCalendar writeDays(ScheduleCalendar.Available calendar) {
        copyServiceDays(calendar);
        PostgresFailures.requireNotInterrupted();
        try {
            fillScheduleDays(calendar);
            return new WrittenCalendar(null, countUnknownServiceTrips(calendar.knownServices()));
        } catch (SQLException failure) {
            throw PostgresFailures.translate("write schedule days", failure);
        }
    }

    private void copyServiceDays(ScheduleCalendar.Available calendar) {
        try (var copy = PostgresScheduleWriter.CopySession.open(manager, "SERVICE_DAYS", COPY_SERVICE_DAYS_SQL)) {
            calendar.forEachServiceDay((service, date) -> copy.write(versionKey, service, date));
            copy.finish();
        }
    }

    private void fillScheduleDays(ScheduleCalendar.Available calendar) throws SQLException {
        try (var statement = connection.prepareStatement(FILL_SCHEDULE_DAYS_SQL)) {
            statement.setLong(1, versionKey);
            statement.setLong(2, versionKey);
            statement.setLong(3, versionKey);
            statement.setObject(4, calendar.firstDate());
            statement.setInt(5, Math.toIntExact(ChronoUnit.DAYS.between(calendar.firstDate(), calendar.lastDate())));
            statement.executeUpdate();
        }
    }

    private long countUnknownServiceTrips(Set<String> knownServices) throws SQLException {
        try (var statement = connection.prepareStatement(COUNT_UNKNOWN_SERVICE_TRIPS_SQL)) {
            statement.setLong(1, versionKey);
            statement.setArray(2, connection.createArrayOf("text", knownServices.toArray()));
            try (var result = statement.executeQuery()) {
                result.next();
                return result.getLong(1);
            }
        }
    }
}
