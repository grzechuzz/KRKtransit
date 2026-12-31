package pl.krktransit.schedule.adapter.outbound.postgres;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import pl.krktransit.schedule.application.port.ScheduleWriter;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;

final class PostgresVersionImport {
    private static final String ANALYZE_SQL = "ANALYZE gtfs_schedule.trips, gtfs_schedule.stop_times";

    private record ImportedVersion(long versionKey, PostgresCalendarWriter.WrittenCalendar calendar) {}

    private final Connection connection;
    private final Clock clock;
    private final PostgresVersions.FeedVersion feed;
    private final ScheduleHash hash;
    private final Consumer<ScheduleWriter> load;

    PostgresVersionImport(Connection connection, Clock clock, PostgresVersions.FeedVersion feed, ScheduleHash hash,
                          Consumer<ScheduleWriter> load) {
        this.connection = connection;
        this.clock = clock;
        this.feed = feed;
        this.hash = hash;
        this.load = load;
    }

    PostgresCalendarWriter.WrittenCalendar publish(Optional<PostgresVersions.StoredVersion> outdated)
            throws SQLException {
        if (outdated.isPresent()) {
            PostgresVersions.retire(connection, outdated.get().versionKey(), clock.instant());
        }
        var imported = importVersion(clock.instant(), null);
        PostgresVersions.activate(connection, feed, imported.versionKey(), clock.instant());
        return imported.calendar();
    }

    PostgresCalendarWriter.WrittenCalendar rebuild(PostgresVersions.StoredVersion outdated) throws SQLException {
        PostgresVersions.retire(connection, outdated.versionKey(), clock.instant());
        var imported = importVersion(outdated.publishedAt(), outdated.supersededAt());
        if (feed.isCurrent(outdated)) {
            PostgresVersions.pointCurrent(connection, feed.feedKey(), imported.versionKey());
        }
        return imported.calendar();
    }

    private ImportedVersion importVersion(Instant publishedAt, Instant supersededAt) throws SQLException {
        long versionKey = PostgresVersions.create(connection, feed.feedKey(), hash, publishedAt, supersededAt);
        var writer = new PostgresScheduleWriter(connection, versionKey);
        load.accept(writer);
        var calendar = writer.writtenCalendar();
        PostgresVersions.completeProjection(connection, versionKey, calendar.issue());
        refreshStatistics();
        PostgresFailures.requireNotInterrupted();
        return new ImportedVersion(versionKey, calendar);
    }

    private void refreshStatistics() throws SQLException {
        try (var statement = connection.prepareStatement(ANALYZE_SQL)) {
            statement.execute();
        }
    }
}
