package pl.krktransit.schedule.adapter.outbound.gtfscsv;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.commons.csv.CSVRecord;
import pl.krktransit.schedule.domain.schedule.ServiceDateException;
import pl.krktransit.schedule.domain.schedule.WeeklyService;

final class GtfsCalendarRow {
    private static final String EIGHT_DIGITS = "[0-9]{8}";
    private final CSVRecord row;

    GtfsCalendarRow(CSVRecord row) {
        this.row = row;
    }

    WeeklyService weeklyService() {
        return new WeeklyService(row.get("service_id"), days(), date("start_date"), date("end_date"));
    }

    ServiceDateException serviceDateException() {
        return new ServiceDateException(row.get("service_id"), date("date"), exceptionType());
    }

    private Set<DayOfWeek> days() {
        return Arrays.stream(DayOfWeek.values()).filter(this::runsOn).collect(Collectors.toSet());
    }

    private boolean runsOn(DayOfWeek day) {
        String column = day.name().toLowerCase(Locale.ROOT);
        return switch (stripped(column)) {
            case "0" -> false;
            case "1" -> true;
            default -> throw invalid(column);
        };
    }

    private ServiceDateException.Type exceptionType() {
        return switch (stripped("exception_type")) {
            case "1" -> ServiceDateException.Type.ADDED;
            case "2" -> ServiceDateException.Type.REMOVED;
            default -> throw invalid("exception_type");
        };
    }

    private LocalDate date(String column) {
        String value = stripped(column);
        if (!value.matches(EIGHT_DIGITS)) throw invalid(column);
        LocalDate date = parseDate(column, value);
        if (date.getYear() < 1) throw invalid(column);
        return date;
    }

    private static LocalDate parseDate(String column, String value) {
        try {
            return LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE);
        } catch (DateTimeParseException failure) {
            throw invalid(column);
        }
    }

    private String stripped(String column) {
        return row.get(column).strip();
    }

    private static IllegalArgumentException invalid(String column) {
        return new IllegalArgumentException("invalid GTFS calendar value in column " + column);
    }
}
