package pl.krktransit.schedule.adapter.outbound.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static pl.krktransit.schedule.domain.schedule.BoardingType.COORDINATE_WITH_DRIVER;
import static pl.krktransit.schedule.domain.schedule.BoardingType.PHONE_AGENCY;
import static pl.krktransit.schedule.domain.schedule.BoardingType.REGULAR;
import static pl.krktransit.schedule.domain.schedule.BoardingType.UNAVAILABLE;

import java.sql.SQLException;
import java.text.MessageFormat;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import pl.krktransit.schedule.application.importing.ImportFailure;
import pl.krktransit.schedule.application.importing.OutdatedVersion;
import pl.krktransit.schedule.application.importing.PublicationOutcome;
import pl.krktransit.schedule.application.port.ScheduleWriter;
import pl.krktransit.schedule.bootstrap.MigrationCommand;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.schedule.BoardingType;
import pl.krktransit.schedule.domain.schedule.CalendarIssue;
import pl.krktransit.schedule.domain.schedule.Route;
import pl.krktransit.schedule.domain.schedule.ScheduleCalendar;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;
import pl.krktransit.schedule.domain.schedule.ServiceDateException;
import pl.krktransit.schedule.domain.schedule.Stop;
import pl.krktransit.schedule.domain.schedule.StopTime;
import pl.krktransit.schedule.domain.schedule.Trip;
import pl.krktransit.schedule.domain.schedule.WeeklyService;
import pl.krktransit.schedule.support.SchedulePostgresContainer;

@Testcontainers
@Timeout(60)
class PostgresProjectionIT {
    private static final String ROUTE_TYPES_SQL = "SELECT concat_ws('|', r.route_id, coalesce(r.route_type::text, 'none')) "
            + "FROM gtfs_schedule.routes r JOIN gtfs_schedule.schedule_versions v ON v.version_key = r.version_key "
            + "JOIN gtfs_schedule.feeds f ON f.feed_key = v.feed_key WHERE f.source_id = ? ORDER BY r.route_id";
    private static final String BOARDING_RULES_SQL = "SELECT concat_ws('|', st.stop_sequence, st.pickup_type, st.drop_off_type) "
            + "FROM gtfs_schedule.stop_times st JOIN gtfs_schedule.schedule_versions v ON v.version_key = st.version_key "
            + "JOIN gtfs_schedule.feeds f ON f.feed_key = v.feed_key WHERE f.source_id = ? ORDER BY st.stop_sequence";
    private static final String SERVICE_DAYS_SQL = "SELECT concat_ws('|', sd.service_date, sd.service_id) "
            + "FROM gtfs_schedule.service_days sd JOIN gtfs_schedule.schedule_versions v ON v.version_key = sd.version_key "
            + "JOIN gtfs_schedule.feeds f ON f.feed_key = v.feed_key WHERE f.source_id = ? ORDER BY sd.service_date, sd.service_id";
    private static final String SCHEDULE_DAYS_SQL = "SELECT concat_ws('|', sd.service_date, sd.trips_count) "
            + "FROM gtfs_schedule.schedule_days sd JOIN gtfs_schedule.schedule_versions v ON v.version_key = sd.version_key "
            + "JOIN gtfs_schedule.feeds f ON f.feed_key = v.feed_key WHERE f.source_id = ? ORDER BY sd.service_date";
    private static final String VERSIONS_SQL = "SELECT concat_ws('|', left(v.zip_hash, 1), v.planner_format, "
            + "coalesce(v.calendar_issue, 'none')) FROM gtfs_schedule.schedule_versions v "
            + "JOIN gtfs_schedule.feeds f ON f.feed_key = v.feed_key WHERE f.source_id = ? ORDER BY v.version_key";
    private static final String VERSION_DATES_SQL = "SELECT concat_ws('|', left(v.zip_hash, 1), v.planner_format, "
            + "to_char(v.published_at AT TIME ZONE 'UTC', 'HH24:MI'), "
            + "coalesce(to_char(v.superseded_at AT TIME ZONE 'UTC', 'HH24:MI'), 'none'), "
            + "coalesce(to_char(v.deleting_at AT TIME ZONE 'UTC', 'HH24:MI'), 'none'), "
            + "CASE WHEN f.current_version_key = v.version_key THEN 'current' ELSE 'past' END) "
            + "FROM gtfs_schedule.schedule_versions v JOIN gtfs_schedule.feeds f ON f.feed_key = v.feed_key "
            + "WHERE f.source_id = ? ORDER BY v.version_key";
    private static final String OUTDATE_VERSIONS_SQL = "UPDATE gtfs_schedule.schedule_versions v "
            + "SET planner_format = 0, calendar_issue = NULL FROM gtfs_schedule.feeds f "
            + "WHERE f.feed_key = v.feed_key AND f.source_id = ? AND v.zip_hash = ?";
    private static final String REJECT_DAY_SQL = "ALTER TABLE gtfs_schedule.schedule_days "
            + "ADD CONSTRAINT rejected_day CHECK (service_date <> DATE '2027-01-01')";
    private static final String ALLOW_DAY_SQL = "ALTER TABLE gtfs_schedule.schedule_days DROP CONSTRAINT rejected_day";

    @Container
    private static final SchedulePostgresContainer POSTGRES = new SchedulePostgresContainer();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-17T12:00:00Z"), ZoneOffset.UTC);
    private static final ScheduleHash FIRST = new ScheduleHash("a".repeat(64));
    private static final ScheduleHash SECOND = new ScheduleHash("b".repeat(64));
    private static final ScheduleHash THIRD = new ScheduleHash("c".repeat(64));
    private static final LocalDate MONDAY = LocalDate.of(2026, 10, 5);
    private static final ScheduleCalendar NO_FILES = new ScheduleCalendar.Unavailable(CalendarIssue.MISSING_FILES);
    private static DataSource source;

    @BeforeAll
    static void migrateOwnedDatabase() {
        source = POSTGRES.dataSource();
        MigrationCommand.migrate(source);
    }

    @Test
    void storesRouteTypeAndBoardingRulesForEveryStopTime() throws SQLException {
        FeedId feed = uniqueFeed();

        new PostgresSchedulePublication(source, CLOCK).publish(feed, FIRST, writer -> loadBoardingRules(writer, feed));

        assertThat(values(ROUTE_TYPES_SQL, feed)).containsExactly(
                feed.scope("bus") + "|3", feed.scope("tram") + "|900", feed.scope("untyped") + "|none");
        assertThat(values(BOARDING_RULES_SQL, feed)).containsExactly("1|0|1", "2|1|0", "3|2|3", "4|3|2");
    }

    @Test
    void writesARowForEveryCoveredDayIncludingZero() throws SQLException {
        FeedId feed = uniqueFeed();
        var weekday = new WeeklyService("weekday", Set.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY),
                MONDAY, MONDAY.plusDays(3));
        var calendar = ScheduleCalendar.of(List.of(weekday), List.of(
                removed("weekday", MONDAY.plusDays(1)), added("extra", MONDAY.plusDays(2)),
                added("without trips", MONDAY.plusDays(4)), removed("extra", MONDAY.plusDays(5))));

        new PostgresSchedulePublication(source, CLOCK).publish(feed, FIRST,
                writer -> loadTrips(writer, feed, List.of("weekday", "weekday", "extra"), calendar));

        assertThat(values(SERVICE_DAYS_SQL, feed)).containsExactly("2026-10-05|weekday",
                "2026-10-07|extra", "2026-10-07|weekday", "2026-10-09|without trips");
        assertThat(values(SCHEDULE_DAYS_SQL, feed)).containsExactly("2026-10-05|2", "2026-10-06|0",
                "2026-10-07|3", "2026-10-08|0", "2026-10-09|0", "2026-10-10|0");
        assertThat(values(VERSIONS_SQL, feed)).containsExactly("a|1|none");
    }

    @Test
    void warnsOnlyAboutTripsOfUnknownServices() {
        FeedId feed = uniqueFeed();
        var publication = new PostgresSchedulePublication(source, CLOCK);
        var calendar = ScheduleCalendar.of(List.of(),
                List.of(added("weekday", MONDAY), removed("without days", MONDAY)));

        assertThat(warningsOf(() -> publication.publish(feed, FIRST, writer -> loadTrips(writer, feed,
                List.of("weekday", "without days"), calendar)))).isEmpty();
        assertThat(warningsOf(() -> publication.publish(feed, SECOND, writer -> loadTrips(writer, feed,
                List.of("weekday", "without days", "hostile-unknown", "other-unknown"), calendar))))
                .containsExactly("Feed " + feed + ", hash " + SECOND.value()
                        + ": 2 trips use services missing from the calendar");
    }

    @Test
    void failureHalfwayRollsBackRowsFormatAndIssue() throws SQLException {
        FeedId feed = uniqueFeed();
        var publication = new PostgresSchedulePublication(source, CLOCK);
        assertThat(warningsOf(() -> publication.publish(feed, FIRST,
                writer -> loadTrips(writer, feed, List.of("weekday"), NO_FILES))))
                .containsExactly("Feed " + feed + ", hash " + FIRST.value() + " has no calendar: MISSING_FILES");
        var calendar = ScheduleCalendar.of(List.of(), List.of(added("weekday", LocalDate.of(2027, 1, 1))));

        execute(REJECT_DAY_SQL);
        try {
            assertRejected(ImportFailure.Kind.VALIDATION, () -> publication.publish(feed, SECOND,
                    writer -> loadTrips(writer, feed, List.of("weekday"), calendar)));
        } finally {
            execute(ALLOW_DAY_SQL);
        }
        assertOnlyFirstVersionRemains(feed);

        try {
            assertRejected(ImportFailure.Kind.CANCELLED, () -> publication.publish(feed, SECOND, writer -> {
                loadTrips(writer, feed, List.of("weekday"), calendar);
                Thread.currentThread().interrupt();
            }));
        } finally {
            Thread.interrupted();
        }
        assertOnlyFirstVersionRemains(feed);
    }

    @Test
    void storesHostileServiceIdsLiterally() throws SQLException {
        FeedId feed = uniqueFeed();
        var services = List.of("quote\"'", "semi;colon", "'); DROP TABLE gtfs_schedule.trips; --", "{a,\"b\"}",
                "tab\tbed", "two\nlines", "\\N", "\\.", "end\n\\.\nof data", "bell\u0007", " padded ",
                "\ud83d\ude8c".repeat(500));
        var calendar = ScheduleCalendar.of(List.of(),
                services.stream().map(service -> added(service, MONDAY)).toList());

        assertThat(warningsOf(() -> new PostgresSchedulePublication(source, CLOCK).publish(feed, FIRST,
                writer -> loadTrips(writer, feed, services, calendar)))).isEmpty();

        assertThat(values(SERVICE_DAYS_SQL, feed)).containsExactlyInAnyOrderElementsOf(
                services.stream().map(service -> "2026-10-05|" + service).toList());
        assertThat(values(SCHEDULE_DAYS_SQL, feed)).containsExactly("2026-10-05|" + services.size());
    }

    @Test
    void publishFollowsTheReplacementTable() throws SQLException {
        FeedId feed = uniqueFeed();
        Consumer<ScheduleWriter> load = writer -> loadBoardingRules(writer, feed);

        assertThat(publicationAt(0).publish(feed, FIRST, load)).isEqualTo(PublicationOutcome.PUBLISHED);
        assertThat(values(VERSION_DATES_SQL, feed)).containsExactly("a|1|12:00|none|none|current");

        assertThat(publicationAt(1).publish(feed, FIRST, unexpectedLoad())).isEqualTo(PublicationOutcome.UNCHANGED);
        assertThat(values(VERSION_DATES_SQL, feed)).containsExactly("a|1|12:00|none|none|current");

        outdate(feed, FIRST);
        assertThat(publicationAt(2).publish(feed, FIRST, load)).isEqualTo(PublicationOutcome.REBUILT);
        assertThat(values(VERSION_DATES_SQL, feed)).containsExactly(
                "a|0|12:00|14:00|14:00|past", "a|1|12:00|none|none|current");

        publicationAt(3).publish(feed, SECOND, load);
        assertThat(publicationAt(4).publish(feed, FIRST, unexpectedLoad())).isEqualTo(PublicationOutcome.REACTIVATED);
        assertThat(values(VERSION_DATES_SQL, feed)).containsExactly("a|0|12:00|14:00|14:00|past",
                "a|1|16:00|none|none|current", "b|1|15:00|16:00|none|past");

        outdate(feed, SECOND);
        assertThat(publicationAt(5).publish(feed, SECOND, load)).isEqualTo(PublicationOutcome.PUBLISHED);
        assertThat(values(VERSION_DATES_SQL, feed)).containsExactly("a|0|12:00|14:00|14:00|past",
                "a|1|16:00|17:00|none|past", "b|0|15:00|16:00|17:00|past", "b|1|17:00|none|none|current");

        publicationAt(24 + 4).purgeExpired(100);
        assertThat(values(VERSION_DATES_SQL, feed)).containsExactly(
                "a|1|16:00|17:00|none|past", "b|1|17:00|none|none|current");
    }

    @Test
    void rebuildKeepsDatesOfCurrentAndSupersededVersions() throws SQLException {
        FeedId feed = uniqueFeed();
        publicationAt(0).publish(feed, FIRST, writer -> loadTrips(writer, feed, List.of("weekday"), NO_FILES));
        publicationAt(1).publish(feed, SECOND, writer -> loadTrips(writer, feed, List.of("weekday"), NO_FILES));
        outdate(feed, FIRST);
        outdate(feed, SECOND);

        for (var hash : List.of(SECOND, FIRST)) {
            assertThat(publicationAt(2).rebuild(new OutdatedVersion(feed, hash),
                    writer -> loadBoardingRules(writer, feed))).isEqualTo(PublicationOutcome.REBUILT);
        }

        assertThat(values(VERSION_DATES_SQL, feed)).containsExactly(
                "a|0|12:00|13:00|14:00|past", "b|0|13:00|14:00|14:00|past",
                "b|1|13:00|none|none|current", "a|1|12:00|13:00|none|past");
        var reader = new PostgresScheduleReader(source, clockAt(2));
        assertThat(reader.tripContext(FIRST, feed.scope("trip")).stops()).hasSize(4);
        assertThat(reader.tripContext(SECOND, feed.scope("trip")).stops()).hasSize(4);

        publicationAt(24 + 2).purgeExpired(100);
        assertThat(values(VERSION_DATES_SQL, feed)).containsExactly("b|1|13:00|none|none|current");
    }

    @Test
    void rebuildSkipsAVersionThatIsNoLongerOutdated() throws SQLException {
        FeedId feed = uniqueFeed();
        publicationAt(0).publish(feed, FIRST, writer -> loadBoardingRules(writer, feed));
        publicationAt(1).publish(feed, SECOND, writer -> loadBoardingRules(writer, feed));
        outdate(feed, FIRST);
        var versions = values(VERSION_DATES_SQL, feed);

        assertThat(publicationAt(2).rebuild(new OutdatedVersion(feed, SECOND), unexpectedLoad()))
                .isEqualTo(PublicationOutcome.UNCHANGED);
        assertThat(publicationAt(24 + 1).rebuild(new OutdatedVersion(feed, FIRST), unexpectedLoad()))
                .isEqualTo(PublicationOutcome.UNCHANGED);
        assertThat(publicationAt(2).rebuild(new OutdatedVersion(feed, THIRD), unexpectedLoad()))
                .isEqualTo(PublicationOutcome.UNCHANGED);

        assertThat(values(VERSION_DATES_SQL, feed)).isEqualTo(versions);
    }

    @Test
    void listsOutdatedCurrentVersionsBeforeNewestSupersededOnes() throws SQLException {
        var feeds = Stream.of(uniqueFeed(), uniqueFeed()).sorted(Comparator.comparing(FeedId::sourceId)).toList();
        FeedId first = feeds.getFirst();
        FeedId second = feeds.getLast();
        for (FeedId feed : feeds.reversed()) {
            for (int hour = 0; hour < 3; hour++) {
                publicationAt(hour).publish(feed, List.of(FIRST, SECOND, THIRD).get(hour),
                        writer -> loadBoardingRules(writer, feed));
            }
            outdate(feed, FIRST);
            outdate(feed, SECOND);
        }
        outdate(second, THIRD);

        assertThat(publicationAt(3).outdatedVersions()).filteredOn(version -> feeds.contains(version.feed()))
                .containsExactly(new OutdatedVersion(second, THIRD), new OutdatedVersion(first, SECOND),
                        new OutdatedVersion(second, SECOND), new OutdatedVersion(first, FIRST),
                        new OutdatedVersion(second, FIRST));
        assertThat(publicationAt(24 + 1).outdatedVersions()).filteredOn(version -> feeds.contains(version.feed()))
                .containsExactly(new OutdatedVersion(second, THIRD), new OutdatedVersion(first, SECOND),
                        new OutdatedVersion(second, SECOND));
        assertThat(publicationAt(3).isUpToDate(first, THIRD)).isTrue();
        assertThat(publicationAt(3).isUpToDate(first, SECOND)).isFalse();
        assertThat(publicationAt(3).isUpToDate(second, THIRD)).isFalse();
    }

    private static PostgresSchedulePublication publicationAt(int hour) {
        return new PostgresSchedulePublication(source, clockAt(hour));
    }

    private static Clock clockAt(int hour) {
        return Clock.offset(CLOCK, Duration.ofHours(hour));
    }

    private static Consumer<ScheduleWriter> unexpectedLoad() {
        return writer -> { throw new AssertionError("Schedule must not be loaded"); };
    }

    private static void outdate(FeedId feed, ScheduleHash hash) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(OUTDATE_VERSIONS_SQL)) {
            statement.setString(1, feed.sourceId());
            statement.setString(2, hash.value());
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }

    private void assertOnlyFirstVersionRemains(FeedId feed) throws SQLException {
        assertThat(values(VERSIONS_SQL, feed)).containsExactly("a|1|MISSING_FILES");
        assertThat(values(SERVICE_DAYS_SQL, feed)).isEmpty();
        assertThat(values(SCHEDULE_DAYS_SQL, feed)).isEmpty();
    }

    private static void assertRejected(ImportFailure.Kind kind, Runnable publishing) {
        assertThatThrownBy(publishing::run).isInstanceOfSatisfying(ImportFailure.class,
                failure -> assertThat(failure.kind()).isEqualTo(kind));
    }

    private static List<String> warningsOf(Runnable publishing) {
        var messages = new ArrayList<String>();
        var handler = new Handler() {
            @Override public void publish(LogRecord record) {
                messages.add(MessageFormat.format(record.getMessage(), record.getParameters()));
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        var logger = Logger.getLogger(PostgresSchedulePublication.class.getPackageName());
        logger.addHandler(handler);
        try {
            publishing.run();
        } finally {
            logger.removeHandler(handler);
        }
        return messages;
    }

    private static void loadBoardingRules(ScheduleWriter writer, FeedId feed) {
        writer.writeRoutes(receiver -> {
            receiver.accept(new Route(feed.scope("bus"), "100", 3));
            receiver.accept(new Route(feed.scope("tram"), "1", 900));
            receiver.accept(new Route(feed.scope("untyped"), "200", null));
        });
        writer.writeStops(receiver -> receiver.accept(new Stop(feed.scope("stop"), "A", null, null, 50.0, 19.0)));
        writer.writeTrips(receiver -> receiver.accept(
                new Trip(feed.scope("trip"), feed.scope("bus"), "service", 0, "Centrum", null)));
        writer.writeStopTimes(receiver -> {
            receiver.accept(stopTime(feed, 1, REGULAR, UNAVAILABLE));
            receiver.accept(stopTime(feed, 2, UNAVAILABLE, REGULAR));
            receiver.accept(stopTime(feed, 3, PHONE_AGENCY, COORDINATE_WITH_DRIVER));
            receiver.accept(stopTime(feed, 4, COORDINATE_WITH_DRIVER, PHONE_AGENCY));
        });
        writer.writeShapePoints(receiver -> {});
        writer.writeCalendar(NO_FILES);
    }

    private static void loadTrips(ScheduleWriter writer, FeedId feed, List<String> services, ScheduleCalendar calendar) {
        writer.writeRoutes(receiver -> receiver.accept(new Route(feed.scope("bus"), "100", 3)));
        writer.writeStops(receiver -> receiver.accept(new Stop(feed.scope("stop"), "A", null, null, 50.0, 19.0)));
        writer.writeTrips(receiver -> {
            for (int trip = 0; trip < services.size(); trip++) {
                receiver.accept(new Trip(feed.scope("trip" + trip), feed.scope("bus"), services.get(trip), 0,
                        "Centrum", null));
            }
        });
        writer.writeStopTimes(receiver -> {});
        writer.writeShapePoints(receiver -> {});
        writer.writeCalendar(calendar);
    }

    private static ServiceDateException added(String service, LocalDate date) {
        return new ServiceDateException(service, date, ServiceDateException.Type.ADDED);
    }

    private static ServiceDateException removed(String service, LocalDate date) {
        return new ServiceDateException(service, date, ServiceDateException.Type.REMOVED);
    }

    private static StopTime stopTime(FeedId feed, int sequence, BoardingType pickup, BoardingType dropOff) {
        return new StopTime(feed.scope("trip"), sequence, feed.scope("stop"), 36_000, 36_000, pickup, dropOff);
    }

    private static FeedId uniqueFeed() {
        return new FeedId("testcity", "pg" + UUID.randomUUID().toString().replace("-", ""));
    }

    private static void execute(String sql) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private List<String> values(String sql, FeedId feed) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(sql)) {
            statement.setString(1, feed.sourceId());
            try (var result = statement.executeQuery()) {
                var values = new ArrayList<String>();
                while (result.next()) values.add(result.getString(1));
                return values;
            }
        }
    }
}
