package pl.krktransit.schedule.domain.schedule;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class ScheduleCalendarTest {
    private static final LocalDate MONDAY = LocalDate.of(2026, 3, 2);

    @Test
    void combinesWeekdaysWithAddedAndRemovedDates() {
        var calendar = available(List.of(weekly("a", MONDAY, MONDAY.plusDays(13), DayOfWeek.MONDAY)),
                List.of(added("a", MONDAY), added("a", MONDAY.plusDays(2)), removed("a", MONDAY.plusDays(7))));

        assertEquals(List.of("a 2026-03-02", "a 2026-03-04"), days(calendar));
    }

    @Test
    void acceptsEitherSourceAlone() {
        var weeklyOnly = available(List.of(weekly("w", MONDAY, MONDAY.plusDays(1), DayOfWeek.TUESDAY)), List.of());
        var exceptionsOnly = available(List.of(), List.of(added("e", MONDAY)));
        var mixed = available(List.of(weekly("w", MONDAY, MONDAY, DayOfWeek.MONDAY)),
                List.of(added("e", MONDAY.plusDays(1))));

        assertEquals(List.of("w 2026-03-03"), days(weeklyOnly));
        assertEquals(List.of("e 2026-03-02"), days(exceptionsOnly));
        assertEquals(List.of("e 2026-03-03", "w 2026-03-02"), days(mixed));
        assertEquals(Set.of("w", "e"), mixed.knownServices());
    }

    @Test
    void keepsKnownServicesWithoutAnyDay() {
        var calendar = available(List.of(weekly("idle", MONDAY, MONDAY.plusDays(6))),
                List.of(removed("gone", MONDAY)));

        assertEquals(List.of(), days(calendar));
        assertEquals(Set.of("idle", "gone"), calendar.knownServices());
    }

    @Test
    void reportsConflictingEntriesButAcceptsIdenticalRepeats() {
        var row = weekly("a", MONDAY, MONDAY, DayOfWeek.MONDAY);
        var repeated = available(List.of(row, weekly("a", MONDAY, MONDAY, DayOfWeek.MONDAY)),
                List.of(added("b", MONDAY), added("b", MONDAY)));

        assertEquals(List.of("a 2026-03-02", "b 2026-03-02"), days(repeated));
        assertIssue(CalendarIssue.CONFLICTING_ENTRIES,
                ScheduleCalendar.of(List.of(row, weekly("a", MONDAY, MONDAY, DayOfWeek.TUESDAY)), List.of()));
        assertIssue(CalendarIssue.CONFLICTING_ENTRIES,
                ScheduleCalendar.of(List.of(), List.of(added("a", MONDAY), removed("a", MONDAY))));
        assertIssue(CalendarIssue.CONFLICTING_ENTRIES, ScheduleCalendar.of(List.of(),
                List.of(removed("a", MONDAY), added("a", MONDAY), added("b", MONDAY.plusYears(10)))));
    }

    @Test
    void coversTheWholeRangeIncludingRemovedDates() {
        var calendar = available(List.of(weekly("a", MONDAY, MONDAY.plusDays(1), DayOfWeek.MONDAY)),
                List.of(removed("a", MONDAY.minusDays(3)), removed("b", MONDAY.plusDays(9))));

        assertEquals(MONDAY.minusDays(3), calendar.firstDate());
        assertEquals(MONDAY.plusDays(9), calendar.lastDate());
    }

    @Test
    void acceptsEightHundredDaysAndRejectsOneMore() {
        var accepted = available(List.of(weekly("a", MONDAY, MONDAY.plusDays(799), DayOfWeek.MONDAY)), List.of());

        assertEquals(MONDAY.plusDays(799), accepted.lastDate());
        assertIssue(CalendarIssue.RANGE_TOO_LONG, ScheduleCalendar.of(
                List.of(weekly("a", MONDAY, MONDAY.plusDays(800), DayOfWeek.MONDAY)), List.of()));
        assertIssue(CalendarIssue.RANGE_TOO_LONG, ScheduleCalendar.of(
                List.of(), List.of(added("a", MONDAY), removed("a", LocalDate.of(9999, 12, 31)))));
    }

    @Test
    void limitsServiceDaysAfterApplyingExceptions() {
        var services = IntStream.range(0, 125).mapToObj(number -> everyDay("s" + number)).toList();
        var extra = added("extra", MONDAY);

        assertEquals(100_000, days(available(services, List.of(added("s0", MONDAY)))).size());
        assertEquals(100_000, days(available(services, List.of(extra, removed("s0", MONDAY)))).size());
        assertIssue(CalendarIssue.TOO_MANY_SERVICE_DAYS, ScheduleCalendar.of(services, List.of(extra)));
    }

    @Test
    void reportsNoDatesForEmptyInput() {
        assertIssue(CalendarIssue.NO_DATES, ScheduleCalendar.of(List.of(), List.of()));
    }

    private static ScheduleCalendar.Available available(List<WeeklyService> weekly,
                                                        List<ServiceDateException> exceptions) {
        return assertInstanceOf(ScheduleCalendar.Available.class, ScheduleCalendar.of(weekly, exceptions));
    }

    private static void assertIssue(CalendarIssue expected, ScheduleCalendar calendar) {
        assertEquals(new ScheduleCalendar.Unavailable(expected), calendar);
    }

    private static List<String> days(ScheduleCalendar.Available calendar) {
        List<String> days = new ArrayList<>();
        calendar.forEachServiceDay((service, date) -> days.add(service + " " + date));
        return days.stream().sorted().toList();
    }

    private static WeeklyService everyDay(String service) {
        return weekly(service, MONDAY, MONDAY.plusDays(799), DayOfWeek.values());
    }

    private static WeeklyService weekly(String service, LocalDate start, LocalDate end, DayOfWeek... days) {
        return new WeeklyService(service, Set.of(days), start, end);
    }

    private static ServiceDateException added(String service, LocalDate date) {
        return new ServiceDateException(service, date, ServiceDateException.Type.ADDED);
    }

    private static ServiceDateException removed(String service, LocalDate date) {
        return new ServiceDateException(service, date, ServiceDateException.Type.REMOVED);
    }
}
