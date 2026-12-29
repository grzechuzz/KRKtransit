package pl.krktransit.schedule.adapter.outbound.gtfscsv;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.apache.commons.csv.CSVParser;
import pl.krktransit.schedule.application.importing.ImportFailure;
import pl.krktransit.schedule.domain.schedule.CalendarIssue;
import pl.krktransit.schedule.domain.schedule.ScheduleCalendar;
import pl.krktransit.schedule.domain.schedule.ServiceDateException;
import pl.krktransit.schedule.domain.schedule.WeeklyService;

final class GtfsCalendarReader {
    private static final int MAX_FILE_BYTES = 1024 * 1024;
    private final ZipFile zip;
    private final StreamingGtfsParser.ReadBudget budget;

    GtfsCalendarReader(ZipFile zip, StreamingGtfsParser.ReadBudget budget) {
        this.zip = zip;
        this.budget = budget;
    }

    ScheduleCalendar read() {
        Optional<byte[]> weekly = contents(GtfsTable.CALENDAR);
        Optional<byte[]> exceptions = contents(GtfsTable.CALENDAR_DATES);
        if (weekly.isEmpty() && exceptions.isEmpty()) {
            return new ScheduleCalendar.Unavailable(CalendarIssue.MISSING_FILES);
        }
        return evaluate(weekly, exceptions);
    }

    private static ScheduleCalendar evaluate(Optional<byte[]> weekly, Optional<byte[]> exceptions) {
        List<WeeklyService> services;
        List<ServiceDateException> dates;
        try {
            services = rows(GtfsTable.CALENDAR, weekly, GtfsCalendarRow::weeklyService);
            dates = rows(GtfsTable.CALENDAR_DATES, exceptions, GtfsCalendarRow::serviceDateException);
        } catch (IOException | UncheckedIOException | IllegalArgumentException invalidContent) {
            return new ScheduleCalendar.Unavailable(CalendarIssue.INVALID_CONTENT);
        }
        return ScheduleCalendar.of(services, dates);
    }

    private static <T> List<T> rows(GtfsTable table, Optional<byte[]> contents, Function<GtfsCalendarRow, T> mapper)
            throws IOException {
        if (contents.isEmpty()) return List.of();
        try (var reader = StreamingGtfsParser.decode(new ByteArrayInputStream(contents.get()));
             var csv = StreamingGtfsParser.FORMAT.parse(reader)) {
            requireHeaders(table, csv);
            var rows = new ArrayList<T>();
            for (var record : csv) {
                StreamingGtfsParser.checkCancellation();
                rows.add(mapper.apply(new GtfsCalendarRow(record)));
            }
            return rows;
        }
    }

    private static void requireHeaders(GtfsTable table, CSVParser csv) {
        if (!csv.getHeaderMap().keySet().containsAll(table.requiredColumns())) {
            throw new IllegalArgumentException(table.filename() + " is missing a required column");
        }
    }

    private Optional<byte[]> contents(GtfsTable table) {
        StreamingGtfsParser.checkCancellation();
        String filename = table.filename();
        ZipEntry entry = zip.getEntry(filename);
        if (entry == null || entry.isDirectory()) return Optional.empty();
        try {
            byte[] contents = readWithinLimit(entry);
            StreamingGtfsParser.checkCancellation();
            requireAllowedSize(filename, contents);
            return Optional.of(contents);
        } catch (IOException failure) {
            StreamingGtfsParser.checkCancellation();
            throw new ImportFailure(ImportFailure.Kind.VALIDATION,
                    "Cannot parse " + filename + ": " + failure.getMessage(), failure);
        }
    }

    private byte[] readWithinLimit(ZipEntry entry) throws IOException {
        try (var input = StreamingGtfsParser.open(zip, entry, budget)) {
            return input.readNBytes(MAX_FILE_BYTES + 1);
        }
    }

    private static void requireAllowedSize(String filename, byte[] contents) {
        if (contents.length > MAX_FILE_BYTES) {
            throw new ImportFailure(ImportFailure.Kind.VALIDATION,
                    filename + " exceeds " + MAX_FILE_BYTES + " uncompressed bytes");
        }
    }
}
