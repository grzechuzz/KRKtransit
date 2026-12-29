package pl.krktransit.schedule.adapter.outbound.gtfscsv;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static pl.krktransit.schedule.domain.schedule.BoardingType.COORDINATE_WITH_DRIVER;
import static pl.krktransit.schedule.domain.schedule.BoardingType.PHONE_AGENCY;
import static pl.krktransit.schedule.domain.schedule.BoardingType.REGULAR;
import static pl.krktransit.schedule.domain.schedule.BoardingType.UNAVAILABLE;
import static pl.krktransit.schedule.domain.schedule.CalendarIssue.CONFLICTING_ENTRIES;
import static pl.krktransit.schedule.domain.schedule.CalendarIssue.INVALID_CONTENT;
import static pl.krktransit.schedule.domain.schedule.CalendarIssue.MISSING_FILES;
import static pl.krktransit.schedule.domain.schedule.CalendarIssue.NO_DATES;
import static pl.krktransit.schedule.domain.schedule.CalendarIssue.RANGE_TOO_LONG;
import static pl.krktransit.schedule.domain.schedule.CalendarIssue.TOO_MANY_SERVICE_DAYS;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntUnaryOperator;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import pl.krktransit.schedule.application.importing.ImportFailure;
import pl.krktransit.schedule.application.port.RowSource;
import pl.krktransit.schedule.application.port.ScheduleWriter;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.schedule.CalendarIssue;
import pl.krktransit.schedule.domain.schedule.Route;
import pl.krktransit.schedule.domain.schedule.ScheduleCalendar;
import pl.krktransit.schedule.domain.schedule.ShapePoint;
import pl.krktransit.schedule.domain.schedule.Stop;
import pl.krktransit.schedule.domain.schedule.StopTime;
import pl.krktransit.schedule.domain.schedule.Trip;

class StreamingGtfsParserTest {
    private static final FeedId FEED = new FeedId("krakow", "mpk");
    private static final int MEBIBYTE = 1_048_576;
    private static final int CENTRAL_CHECKSUM = 16;
    private static final int CENTRAL_UNCOMPRESSED_SIZE = 24;
    private final StreamingGtfsParser parser = new StreamingGtfsParser();
    @TempDir Path temporary;

    @Test
    void streamsScopedIdsQuotedFieldsNullableValuesAndTimesAboveMidnight() throws IOException {
        var sink = parse(new GtfsZipFixture());

        assertThat(sink.tables).containsExactly("routes", "stops", "trips", "stop_times", "shapes");
        assertThat(sink.routes).containsExactly(new Route("krakow:mpk:001", "010", null));
        assertThat(sink.stops).containsExactly(new Stop("krakow:mpk:001", "Main, Station", "001",
                null, 50.1, 19.9));
        assertThat(sink.trips).containsExactly(new Trip("krakow:mpk:0001", "krakow:mpk:001",
                "weekday", 0, "Central", "krakow:mpk:shape1"));
        assertThat(sink.times).containsExactly(new StopTime("krakow:mpk:0001", 1, "krakow:mpk:001", 90600, 90630,
                REGULAR, REGULAR));
        assertThat(sink.completed).containsExactlyElementsOf(sink.tables);
    }

    @Test
    void acceptsBomExtraColumnsAndUnusedFiles() throws IOException {
        var fixture = new GtfsZipFixture()
                .file("routes.txt", "\ufeffroute_id,route_short_name,ignored\n001,010,anything\n")
                .file("calendar.txt", "unused\nanything\n");

        var sink = parse(fixture);

        assertThat(sink.routes).hasSize(1);
        assertThat(sink.calendar).isEqualTo(new ScheduleCalendar.Unavailable(CalendarIssue.INVALID_CONTENT));
    }

    @ParameterizedTest
    @ValueSource(strings = {"routes.txt", "stops.txt", "trips.txt", "stop_times.txt", "shapes.txt"})
    void rejectsMissingMappedFiles(String name) throws IOException {
        assertInvalid(new GtfsZipFixture().remove(name), name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"routes.txt", "stops.txt", "trips.txt", "stop_times.txt"})
    void rejectsEmptyCoreTables(String name) throws IOException {
        assertInvalid(new GtfsZipFixture().file(name, headers(name)), name);
    }

    @Test
    void requiresMappedHeadersEvenWhenShapesHaveNoRows() throws IOException {
        assertInvalid(new GtfsZipFixture().file("shapes.txt", "shape_id,shape_pt_lat,shape_pt_lon\n"),
                "shape_pt_sequence");
    }

    @Test
    void acceptsShapesWithoutPointsAndImportsTripsWithoutShapeReferences() throws IOException {
        var fixture = new GtfsZipFixture()
                .file("shapes.txt", headers("shapes.txt"))
                .file("trips.txt", headers("trips.txt") + "0001,001,weekday,,,\n");

        var sink = parse(fixture);

        assertThat(sink.points).isEmpty();
        assertThat(sink.trips.getFirst()).isEqualTo(new Trip("krakow:mpk:0001", "krakow:mpk:001",
                "weekday", null, null, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {",010", " ,010", "\t,010"})
    void rejectsBlankOriginalIdsBeforePrefixing(String row) throws IOException {
        assertInvalid(new GtfsZipFixture().file("routes.txt", headers("routes.txt") + row + "\n"), "route_id");
    }

    @Test
    void rejectsBlankRequiredReferencesWithoutChangingValidOriginalIds() throws IOException {
        assertInvalid(new GtfsZipFixture().file("trips.txt", headers("trips.txt")
                + "0001, ,weekday,0,Central,shape1\n"), "route_id");
        var sink = parse(new GtfsZipFixture().file("routes.txt", headers("routes.txt") + " 001 ,010\n"));
        assertThat(sink.routes.getFirst().id()).isEqualTo("krakow:mpk: 001 ");
    }

    @Test
    void preservesColonsWhenScopingSourceIdsAndReferences() throws IOException {
        var sink = parse(new GtfsZipFixture()
                .file("routes.txt", headers("routes.txt") + "provider:001,010\n")
                .file("trips.txt", headers("trips.txt") + "vehicle:0001,provider:001,weekday,0,Central,shape:1\n")
                .file("stop_times.txt", headers("stop_times.txt") + "vehicle:0001,1,001,25:10:00,25:10:30\n"));

        assertThat(sink.routes.getFirst().id()).isEqualTo("krakow:mpk:provider:001");
        assertThat(sink.trips.getFirst().routeId()).isEqualTo("krakow:mpk:provider:001");
        assertThat(sink.trips.getFirst().id()).isEqualTo("krakow:mpk:vehicle:0001");
        assertThat(sink.trips.getFirst().shapeId()).isEqualTo("krakow:mpk:shape:1");
        assertThat(sink.times.getFirst().tripId()).isEqualTo("krakow:mpk:vehicle:0001");
    }

    @Test
    void acceptsMissingOptionalTrailingCellsAsPythonDictReaderDoes() throws IOException {
        var sink = parse(new GtfsZipFixture()
                .file("stops.txt", headers("stops.txt") + "001,Main\n")
                .file("trips.txt", headers("trips.txt") + "0001,001,weekday\n"));

        assertThat(sink.stops.getFirst()).isEqualTo(new Stop("krakow:mpk:001", "Main", null, null, null, null));
        assertThat(sink.trips.getFirst().directionId()).isNull();
        assertThat(sink.trips.getFirst().headsign()).isNull();
        assertThat(sink.trips.getFirst().shapeId()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"mpk", "mobilis", "tram"})
    void distinguishesAbsentTripShapeReferencesFromActualOriginalIds(String source) throws IOException {
        var fixture = new GtfsZipFixture().file("trips.txt", headers("trips.txt")
                + "0001,001,weekday,0,Central,\n"
                + "0002,001,weekday,0,Central\n"
                + "0003,001,weekday\n"
                + "0004,001,weekday,0,Central,None\n"
                + "0005,001,weekday,0,Central, shape:1 \n");
        var feed = new FeedId("krakow", source);
        var sink = new Rows();

        parser.parse(feed, fixture.write(temporary), sink);

        assertThat(sink.trips).hasSize(5);
        assertThat(sink.trips.subList(0, 3)).allSatisfy(trip -> assertThat(trip.shapeId()).isNull());
        assertThat(sink.trips.get(3).shapeId()).isEqualTo(feed.scope("None"));
        assertThat(sink.trips.get(4).shapeId()).isEqualTo(feed.scope(" shape:1 "));
        assertThat(sink.points).hasSize(1);
    }

    @Test
    void retainsDuplicateShapeSequencesAndDoesNotValidateRangesOrChronology() throws IOException {
        var fixture = new GtfsZipFixture()
                .file("shapes.txt", headers("shapes.txt") + "shape1,150,219,1\nshape1,150,219,1\n")
                .file("stop_times.txt", headers("stop_times.txt")
                        + "0001,3,001,25:10:00,25:09:00\n0001,9,001,24:00:00,24:00:00\n");

        var sink = parse(fixture);

        assertThat(sink.points).hasSize(2);
        assertThat(sink.times).extracting(StopTime::sequence).containsExactly(3, 9);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e400", "-1e400", "1e-400", "50.1d", "50.1f", "0x1.2p3d"})
    void rejectsNumbersThatPostgresWouldRejectInsteadOfSilentlyConvertingThem(String latitude) throws IOException {
        assertInvalid(new GtfsZipFixture().file("shapes.txt", headers("shapes.txt")
                + "shape1," + latitude + ",19.9,1\n"), "shape_pt_lat");
    }

    @Test
    void preservesPostgresExponentHexAndCaseInsensitiveSpecialValueInputs() throws IOException {
        var sink = parse(new GtfsZipFixture().file("shapes.txt", headers("shapes.txt")
                + "shape1,5.01e1,19.9,1\n"
                + "shape1,inf,-INFINITY,2\n"
                + "shape1,nan,NaN(payload),3\n"
                + "shape1,0x1.2p3,0x1.2,4\n"
                + "shape1,1e-323,0e-999,5\n"));

        assertThat(sink.points.get(0).latitude()).isEqualTo(50.1);
        assertThat(sink.points.get(1).latitude()).isEqualTo(Double.POSITIVE_INFINITY);
        assertThat(sink.points.get(1).longitude()).isEqualTo(Double.NEGATIVE_INFINITY);
        assertThat(sink.points.get(2).latitude()).isNaN();
        assertThat(sink.points.get(2).longitude()).isNaN();
        assertThat(sink.points.get(3).latitude()).isEqualTo(9.0);
        assertThat(sink.points.get(3).longitude()).isEqualTo(1.125);
        assertThat(sink.points.get(4).latitude()).isEqualTo(1e-323);
        assertThat(sink.points.get(4).longitude()).isZero();
    }

    @Test
    void rejectsMalformedTimesAndTruncatedRowsWithContext() throws IOException {
        assertInvalid(new GtfsZipFixture().file("stop_times.txt", headers("stop_times.txt")
                + "0001,1,001,25:60:00,25:10:00\n"), "stop_times.txt");
        assertInvalid(new GtfsZipFixture().file("stops.txt", headers("stops.txt") + "001\n"), "stops.txt");
    }

    @Test
    void rejectsInvalidZipAndLimitsDecompressedBytes() throws IOException {
        var invalidZip = Files.writeString(temporary.resolve("broken.zip"), "not a zip");
        assertThatThrownBy(() -> parser.parse(FEED, invalidZip, new Rows()))
                .isInstanceOf(ImportFailure.class);
        var zip = new GtfsZipFixture().write(temporary);
        assertThatThrownBy(() -> new StreamingGtfsParser(20).parse(FEED, zip, new Rows()))
                .isInstanceOf(ImportFailure.class).hasMessageContaining("limit");
    }

    @ParameterizedTest
    @ValueSource(strings = {"routes.txt", "stops.txt", "trips.txt", "stop_times.txt", "shapes.txt"})
    void rejectsChecksumMismatchInEveryMappedFile(String filename) throws IOException {
        var zip = new GtfsZipFixture().write(temporary);
        corruptChecksum(zip, filename);

        assertThatThrownBy(() -> parser.parse(FEED, zip, new Rows()))
                .isInstanceOfSatisfying(ImportFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(ImportFailure.Kind.VALIDATION))
                .hasMessageContaining(filename);
    }

    @Test
    void leavesPersistenceFailuresUnchanged() throws IOException {
        var failure = new ImportFailure(ImportFailure.Kind.PERSISTENCE, "COPY failed");
        var zip = new GtfsZipFixture().write(temporary);
        var sink = new Rows() {
            @Override public void writeRoutes(RowSource<Route> rows) {
                rows.forEach(row -> { throw failure; });
            }
        };

        assertThatThrownBy(() -> parser.parse(FEED, zip, sink)).isSameAs(failure);
    }

    @Test
    void rejectsEmptyCoreDataInsideItsSourceBeforeCompletingTheWrite() throws IOException {
        var zip = new GtfsZipFixture().file("stop_times.txt", headers("stop_times.txt")).write(temporary);
        var writer = new Rows();

        assertThatThrownBy(() -> parser.parse(FEED, zip, writer))
                .isInstanceOfSatisfying(ImportFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(ImportFailure.Kind.VALIDATION))
                .hasMessageContaining("stop_times.txt");
        assertThat(writer.tables).containsExactly("routes", "stops", "trips", "stop_times");
        assertThat(writer.completed).containsExactly("routes", "stops", "trips");
    }

    @Test
    void stopsReadingOtherTablesWhenTheWriterFails() throws IOException {
        var failure = new ImportFailure(ImportFailure.Kind.PERSISTENCE, "Cannot open stops COPY");
        var zip = new GtfsZipFixture().write(temporary);
        var writer = new Rows() {
            @Override public void writeStops(RowSource<Stop> rows) { throw failure; }
        };

        assertThatThrownBy(() -> parser.parse(FEED, zip, writer)).isSameAs(failure);
        assertThat(writer.completed).containsExactly("routes");
        assertThat(writer.trips).isEmpty();
    }

    @Test
    void readsBoardingTypesWithDefaultsAndSafeFallback() throws IOException {
        assertThat(parse(new GtfsZipFixture()).times).extracting(StopTime::pickup, StopTime::dropOff)
                .containsExactly(tuple(REGULAR, REGULAR));

        var sink = parse(new GtfsZipFixture().file("stop_times.txt", boardingRows(
                ",", "0,1", "2,3", " 3 , 2\t", "4,-1", "abc,1.5", " ,99999999999", "\t, ") + "0001,8,001,25:10:00,25:10:30\n"));

        assertThat(sink.times).extracting(StopTime::pickup, StopTime::dropOff).containsExactly(
                tuple(REGULAR, REGULAR), tuple(REGULAR, UNAVAILABLE), tuple(PHONE_AGENCY, COORDINATE_WITH_DRIVER),
                tuple(COORDINATE_WITH_DRIVER, PHONE_AGENCY), tuple(UNAVAILABLE, UNAVAILABLE),
                tuple(UNAVAILABLE, UNAVAILABLE), tuple(REGULAR, UNAVAILABLE), tuple(REGULAR, REGULAR),
                tuple(REGULAR, REGULAR));
    }

    @Test
    void readsOptionalRouteType() throws IOException {
        assertThat(parse(new GtfsZipFixture()).routes).extracting(Route::routeType).containsOnlyNulls();

        var sink = parse(new GtfsZipFixture().file("routes.txt",
                typedRoutes("", "3", "900", "0", "32767", " 900\t", "32768", "-1", "tram", "3.0", " ")
                        + "last,010\n"));

        assertThat(sink.routes).extracting(Route::routeType)
                .containsExactly(null, 3, 900, 0, 32767, 900, null, null, null, null, null, null);
    }

    @Test
    void warnsOncePerFieldWithoutEchoingFeedValues() throws IOException {
        var fixture = new GtfsZipFixture()
                .file("routes.txt", typedRoutes("hostile-type", "70000", "3", " "))
                .file("stop_times.txt", boardingRows("hostile-pickup,0", "8,hostile-drop", "9,1", " , "));

        List<String> warnings = warningsOf(() -> {
            parse(fixture);
            parse(fixture);
        });

        var expected = List.of(
                "Feed krakow:mpk: 2 invalid route_type values replaced with the default",
                "Feed krakow:mpk: 3 invalid pickup_type values replaced with the default",
                "Feed krakow:mpk: 1 invalid drop_off_type values replaced with the default");
        assertThat(warnings).containsExactlyElementsOf(
                Stream.concat(expected.stream(), expected.stream()).toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"calendar.txt", "calendar_dates.txt"})
    void acceptsACalendarOfExactlyOneMebibyteAndRejectsOneByteMore(String filename) throws IOException {
        var accepted = parse(new GtfsZipFixture().file(filename, "0".repeat(MEBIBYTE)));

        assertThat(accepted.completed).containsExactly("routes", "stops", "trips", "stop_times", "shapes");
        assertInvalid(new GtfsZipFixture().file(filename, "0".repeat(MEBIBYTE + 1)),
                filename + " exceeds 1048576 uncompressed bytes");
    }

    @ParameterizedTest
    @ValueSource(strings = {"calendar.txt", "calendar_dates.txt"})
    void stopsAHighlyCompressedCalendarBeforeItsEnd(String filename) throws IOException {
        var zip = new GtfsZipFixture().file(filename, "0".repeat(32 * MEBIBYTE)).write(temporary);
        corruptChecksum(zip, filename);
        changeCentralHeader(zip, filename, CENTRAL_UNCOMPRESSED_SIZE, size -> 10);
        var writer = new Rows();

        assertThatThrownBy(() -> new StreamingGtfsParser(MEBIBYTE + 1).parse(FEED, zip, writer))
                .isInstanceOfSatisfying(ImportFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(ImportFailure.Kind.VALIDATION))
                .hasMessage(filename + " exceeds 1048576 uncompressed bytes");
        assertThat(writer.tables).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"calendar.txt", "calendar_dates.txt"})
    void damagedCalendarOrSharedBudgetRejectsTheWholeZip(String filename) throws IOException {
        var zip = new GtfsZipFixture().file("calendar.txt", "weekly\n").file("calendar_dates.txt", "dates\n")
                .write(temporary);
        long bytes = uncompressedBytes(zip);

        new StreamingGtfsParser(bytes).parse(FEED, zip, new Rows());
        assertThatThrownBy(() -> new StreamingGtfsParser(bytes - 1).parse(FEED, zip, new Rows()))
                .isInstanceOfSatisfying(ImportFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(ImportFailure.Kind.VALIDATION))
                .hasMessageContaining("GTFS uncompressed byte limit exceeded");

        corruptChecksum(zip, filename);
        var writer = new Rows();
        assertThatThrownBy(() -> parser.parse(FEED, zip, writer))
                .isInstanceOfSatisfying(ImportFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(ImportFailure.Kind.VALIDATION))
                .hasMessageContaining(filename);
        assertThat(writer.tables).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {10, MEBIBYTE + 1})
    void interruptionWhileReadingCalendarIsCancelled(int length) throws IOException {
        var path = new GtfsZipFixture().file("calendar.txt", "0".repeat(length)).write(temporary);
        assertCancelledWhileReadingCalendar(path);
        corruptChecksum(path, "calendar.txt");
        assertCancelledWhileReadingCalendar(path);
    }

    private static void assertCancelledWhileReadingCalendar(Path path) throws IOException {
        try (var zip = new InterruptingZip(path)) {
            var reader = new GtfsCalendarReader(zip, new StreamingGtfsParser.ReadBudget(Long.MAX_VALUE));
            assertThatThrownBy(reader::read).isInstanceOfSatisfying(ImportFailure.class,
                    failure -> assertThat(failure.kind()).isEqualTo(ImportFailure.Kind.CANCELLED));
        } finally {
            Thread.interrupted();
        }
    }

    private static final class InterruptingZip extends ZipFile {
        InterruptingZip(Path path) throws IOException { super(path.toFile()); }

        @Override public InputStream getInputStream(ZipEntry entry) throws IOException {
            Thread.currentThread().interrupt();
            return super.getInputStream(entry);
        }
    }

    private static long uncompressedBytes(Path path) throws IOException {
        try (var zip = new ZipFile(path.toFile())) {
            return zip.stream().mapToLong(ZipEntry::getSize).sum();
        }
    }

    @ParameterizedTest
    @MethodSource("unusableCalendars")
    void reportsEachCalendarIssueAndStillPublishes(GtfsZipFixture fixture, CalendarIssue issue) throws IOException {
        var sink = parse(fixture);

        assertThat(sink.completed).containsExactly("routes", "stops", "trips", "stop_times", "shapes");
        assertThat(sink.times).hasSize(1);
        assertThat(sink.calendar).isEqualTo(new ScheduleCalendar.Unavailable(issue));
    }

    private static Stream<Arguments> unusableCalendars() {
        return Stream.of(
                Arguments.of(new GtfsZipFixture(), MISSING_FILES),
                Arguments.of(new GtfsZipFixture().file("calendar.txt/", ""), MISSING_FILES),
                Arguments.of(weekly("weekday,1,1,1,1,1,0,2,20261001,20261031"), INVALID_CONTENT),
                Arguments.of(weekly("weekday,1,1,1,1,1,0,,20261001,20261031"), INVALID_CONTENT),
                Arguments.of(weekly("weekday,1,1,1,1,1,0,0,20261031,20261001"), INVALID_CONTENT),
                Arguments.of(weekly("weekday,1,1,1,1,1,0,0,20261001"), INVALID_CONTENT),
                Arguments.of(weekly("weekday,1,1,1,1,1,0,0,00000101,20261001"), INVALID_CONTENT),
                Arguments.of(weekly("\"weekday\"x,1,1,1,1,1,0,0,20261001,20261031"), INVALID_CONTENT),
                Arguments.of(new GtfsZipFixture().file("calendar.txt", new byte[] {(byte) 0xff}), INVALID_CONTENT),
                Arguments.of(new GtfsZipFixture().file("calendar.txt", ""), INVALID_CONTENT),
                Arguments.of(new GtfsZipFixture().file("calendar_dates.txt", "service_id,date\nweekday,20261001\n"),
                        INVALID_CONTENT),
                Arguments.of(exceptions("weekday,20261001,3"), INVALID_CONTENT),
                Arguments.of(exceptions("weekday,20260230,1"), INVALID_CONTENT),
                Arguments.of(exceptions("weekday,2026-10-01,1"), INVALID_CONTENT),
                Arguments.of(exceptions("weekday,00001001,1"), INVALID_CONTENT),
                Arguments.of(exceptions(",20261001,1"), INVALID_CONTENT),
                Arguments.of(exceptions(" ,20261001,1"), INVALID_CONTENT),
                Arguments.of(exceptions("week\0day,20261001,1"), INVALID_CONTENT),
                Arguments.of(exceptions("s".repeat(501) + ",20261001,1"), INVALID_CONTENT),
                Arguments.of(weekly("weekday,1,1,1,1,1,0,0,20261001,20261031")
                        .file("calendar_dates.txt", "unused\n"), INVALID_CONTENT),
                Arguments.of(exceptions("weekday,20261001,1", "weekday,20261001,2"), CONFLICTING_ENTRIES),
                Arguments.of(exceptions("weekday,20240101,1", "weekday,20260311,1"), RANGE_TOO_LONG),
                Arguments.of(weekly(IntStream.range(0, 20_000).mapToObj(number -> "%05d,1,1,1,1,1,1,1,20260101,20280310"
                        .formatted(number)).toArray(String[]::new)), TOO_MANY_SERVICE_DAYS),
                Arguments.of(weekly(), NO_DATES));
    }

    @Test
    void acceptsPaddedNumbersAndDatesButKeepsServiceIdUntouched() throws IOException {
        var sink = parse(weekly(" weekday , 1,0 ,\t0,0,0,0,0, 20261005,20261012 ")
                .file("calendar_dates.txt", "\ufeff" + headers("calendar_dates.txt")
                        + " weekday , 20261012 , 2\nextra,20261006 , 1 \n"));

        assertThat(sink.calendar).isInstanceOfSatisfying(ScheduleCalendar.Available.class, calendar -> {
            assertThat(calendar.knownServices()).containsExactlyInAnyOrder(" weekday ", "extra");
            assertThat(calendar.firstDate()).isEqualTo(LocalDate.of(2026, 10, 5));
            assertThat(calendar.lastDate()).isEqualTo(LocalDate.of(2026, 10, 12));
            var days = new ArrayList<String>();
            calendar.forEachServiceDay((service, date) -> days.add(service + "|" + date));
            assertThat(days).containsExactlyInAnyOrder(" weekday |2026-10-05", "extra|2026-10-06");
        });
    }

    private static GtfsZipFixture weekly(String... rows) {
        return calendarFile("calendar.txt", rows);
    }

    private static GtfsZipFixture exceptions(String... rows) {
        return calendarFile("calendar_dates.txt", rows);
    }

    private static GtfsZipFixture calendarFile(String name, String... rows) {
        return new GtfsZipFixture().file(name, headers(name) + String.join("\n", rows));
    }

    private static String typedRoutes(String... types) {
        var routes = new StringBuilder("route_id,route_short_name,route_type\n");
        for (int route = 0; route < types.length; route++) {
            routes.append(route).append(",010,").append(types[route]).append('\n');
        }
        return routes.toString();
    }

    private static String boardingRows(String... rules) {
        var times = new StringBuilder(
                "trip_id,stop_sequence,stop_id,arrival_time,departure_time,pickup_type,drop_off_type\n");
        for (int row = 0; row < rules.length; row++) {
            times.append("0001,").append(row + 1).append(",001,25:10:00,25:10:30,").append(rules[row]).append('\n');
        }
        return times.toString();
    }

    private static List<String> warningsOf(Parsing parsing) throws IOException {
        var messages = new ArrayList<String>();
        var handler = new Handler() {
            @Override public void publish(LogRecord record) {
                messages.add(MessageFormat.format(record.getMessage(), record.getParameters()));
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        var logger = Logger.getLogger(StreamingGtfsParser.class.getPackageName());
        logger.addHandler(handler);
        try {
            parsing.run();
        } finally {
            logger.removeHandler(handler);
        }
        return messages;
    }

    private interface Parsing {
        void run() throws IOException;
    }

    private Rows parse(GtfsZipFixture fixture) throws IOException {
        var sink = new Rows();
        parser.parse(FEED, fixture.write(temporary), sink);
        return sink;
    }

    private static void corruptChecksum(Path zip, String filename) throws IOException {
        changeCentralHeader(zip, filename, CENTRAL_CHECKSUM, checksum -> checksum ^ 1);
    }

    private static void changeCentralHeader(Path zip, String filename, int field, IntUnaryOperator change)
            throws IOException {
        byte[] bytes = Files.readAllBytes(zip);
        var headers = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int offset = 0; offset <= bytes.length - 46; offset++) {
            if (headers.getInt(offset) != 0x02014b50) continue;
            int nameLength = Short.toUnsignedInt(headers.getShort(offset + 28));
            String name = new String(bytes, offset + 46, nameLength, StandardCharsets.UTF_8);
            if (!name.equals(filename)) continue;
            headers.putInt(offset + field, change.applyAsInt(headers.getInt(offset + field)));
            Files.write(zip, bytes);
            return;
        }
        throw new IllegalArgumentException("ZIP entry not found: " + filename);
    }

    private void assertInvalid(GtfsZipFixture fixture, String context) throws IOException {
        var zip = fixture.write(temporary);
        assertThatThrownBy(() -> parser.parse(FEED, zip, new Rows()))
                .isInstanceOfSatisfying(ImportFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(ImportFailure.Kind.VALIDATION))
                .hasMessageContaining(context);
    }

    private static String headers(String name) {
        return switch (name) {
            case "routes.txt" -> "route_id,route_short_name\n";
            case "stops.txt" -> "stop_id,stop_name,stop_code,stop_desc,stop_lat,stop_lon\n";
            case "trips.txt" -> "trip_id,route_id,service_id,direction_id,trip_headsign,shape_id\n";
            case "stop_times.txt" -> "trip_id,stop_sequence,stop_id,arrival_time,departure_time\n";
            case "shapes.txt" -> "shape_id,shape_pt_lat,shape_pt_lon,shape_pt_sequence\n";
            case "calendar.txt" -> "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,"
                    + "start_date,end_date\n";
            case "calendar_dates.txt" -> "service_id,date,exception_type\n";
            default -> throw new IllegalArgumentException(name);
        };
    }

    private static class Rows implements ScheduleWriter {
        final List<String> tables = new ArrayList<>();
        final List<String> completed = new ArrayList<>();
        final List<Route> routes = new ArrayList<>();
        final List<Stop> stops = new ArrayList<>();
        final List<Trip> trips = new ArrayList<>();
        final List<StopTime> times = new ArrayList<>();
        final List<ShapePoint> points = new ArrayList<>();
        ScheduleCalendar calendar;

        @Override public void writeRoutes(RowSource<Route> rows) { collect("routes", rows, routes); }
        @Override public void writeStops(RowSource<Stop> rows) { collect("stops", rows, stops); }
        @Override public void writeTrips(RowSource<Trip> rows) { collect("trips", rows, trips); }
        @Override public void writeStopTimes(RowSource<StopTime> rows) { collect("stop_times", rows, times); }
        @Override public void writeShapePoints(RowSource<ShapePoint> rows) { collect("shapes", rows, points); }
        @Override public void writeCalendar(ScheduleCalendar calendar) { this.calendar = calendar; }

        private <T> void collect(String table, RowSource<T> rows, List<T> target) {
            tables.add(table);
            rows.forEach(target::add);
            completed.add(table);
        }
    }
}
