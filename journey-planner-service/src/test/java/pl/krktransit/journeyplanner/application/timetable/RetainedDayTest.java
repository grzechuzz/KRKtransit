package pl.krktransit.journeyplanner.application.timetable;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.BUS;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.CURRENT;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.OLDER;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.TODAY;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.WINDOW;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.current;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.day;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.days;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.loadedFrom;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.missing;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.older;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.plan;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.withTrips;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.application.port.ListedVersion;
import pl.krktransit.journeyplanner.application.port.ListedVersion.State;

class RetainedDayTest {
    private static final ListedVersion CURRENT_FROM_TOMORROW = current(CURRENT, days(1, 13));

    @Test
    void loadedYesterdayAndTodayOutliveTheirVersionWithoutTriggeringAnyWork() {
        Map<LocalDate, Integer> calendar = days(-1, 13);
        calendar.put(day(-1), 0);
        LoadedDays loaded = loadedFrom(older(OLDER, calendar), CURRENT_FROM_TOMORROW);

        FeedPlan plan = plan(List.of(CURRENT_FROM_TOMORROW), WINDOW, Optional.of(loaded));

        assertThat(plan).isInstanceOf(FeedPlan.Load.class);
        assertThat(plan.changes(Optional.of(loaded))).isFalse();
        assertThat(plan.result().orElseThrow().days())
                .containsEntry(day(-1), LoadedDays.Day.loaded(DayState.WITHOUT_TRIPS, OLDER))
                .containsEntry(TODAY, withTrips(OLDER));
    }

    @Test
    void futureDaysAndDaysOutsideTheWindowAreNeverRetained() {
        LoadedDays loaded = loadedFrom(current(OLDER, days(-1, 13)));
        List<ListedVersion> listing = List.of(current(CURRENT, days(3, 13)));

        LoadedDays sameDay = plan(listing, WINDOW, Optional.of(loaded)).result().orElseThrow();
        LoadedDays nextDay = plan(listing, new ServiceWindow(day(1)), Optional.of(sameDay)).result().orElseThrow();

        assertThat(sameDay.datesOf(OLDER)).containsExactly(day(-1), TODAY);
        assertThat(sameDay.days()).containsEntry(day(1), missing(DayState.NOT_COVERED));
        assertThat(nextDay.datesOf(OLDER)).containsExactly(TODAY);
        assertThat(nextDay.days()).doesNotContainKey(day(-1)).containsEntry(day(1), missing(DayState.NOT_COVERED));
    }

    @Test
    void nothingIsRetainedWithoutACalendarOrWithoutAPreviousSnapshot() {
        LoadedDays loaded = loadedFrom(current(OLDER, days(-1, 13)));
        List<ListedVersion> noCalendar = List.of(older(OLDER, days(-1, 13)),
                current(CURRENT, State.NO_CALENDAR, Map.of()));

        FeedPlan dropped = plan(noCalendar, WINDOW, Optional.of(loaded), CURRENT);
        FeedPlan restarted = plan(List.of(CURRENT_FROM_TOMORROW), WINDOW, Optional.empty());

        assertThat(dropped).isEqualTo(new FeedPlan.Unavailable(BUS));
        assertThat(dropped.changes(Optional.of(loaded))).isTrue();
        assertThat(dropped.changes(Optional.empty())).isFalse();
        assertThat(restarted.result().orElseThrow().days())
                .containsEntry(day(-1), missing(DayState.NOT_COVERED))
                .containsEntry(TODAY, missing(DayState.NOT_COVERED));
    }
}
