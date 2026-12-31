package pl.krktransit.journeyplanner.bootstrap;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.NavigableSet;
import java.util.Optional;
import pl.krktransit.journeyplanner.application.port.ListedVersion;
import pl.krktransit.journeyplanner.application.timetable.FeedTimetable;
import pl.krktransit.journeyplanner.application.timetable.RefreshHistory;
import pl.krktransit.journeyplanner.application.timetable.TimetableSize;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;

final class DataHealthLine {
    private static final String NONE = "none";

    private DataHealthLine() {
    }

    static String format(FeedId feed, boolean ready, Optional<FeedTimetable> loaded, RefreshHistory history,
                         Instant now) {
        return "event=planner_data_health feed=" + feed.name() + " ready=" + ready
                + " schedule_age_s=" + scheduleAge(history.currentVersion(feed), loaded, now)
                + " list_age_s=" + history.listedAt().map(readAt -> age(readAt, now)).orElse(NONE)
                + contents(loaded) + " refresh_failures_1m=" + history.drainFailures(feed);
    }

    private static String scheduleAge(Optional<ListedVersion> current, Optional<FeedTimetable> loaded, Instant now) {
        return current.map(listed -> isLoaded(listed, loaded) ? "0" : age(listed.publishedAt(), now)).orElse(NONE);
    }

    private static boolean isLoaded(ListedVersion listed, Optional<FeedTimetable> loaded) {
        return loaded.filter(timetable -> timetable.days().current().equals(listed.version())).isPresent();
    }

    private static String contents(Optional<FeedTimetable> loaded) {
        TimetableSize size = loaded.map(FeedTimetable::size).orElse(TimetableSize.NONE);
        return " last_service_date=" + loaded.flatMap(DataHealthLine::lastDate).map(LocalDate::toString).orElse(NONE)
                + " trips=" + size.trips() + " stop_times=" + size.stopTimes()
                + " skipped_trips=" + loaded.map(FeedTimetable::skippedTrips).orElse(0);
    }

    private static Optional<LocalDate> lastDate(FeedTimetable timetable) {
        NavigableSet<LocalDate> dates = timetable.days().loadedDates();
        return dates.isEmpty() ? Optional.empty() : Optional.of(dates.last());
    }

    private static String age(Instant since, Instant now) {
        return Long.toString(Duration.between(since, now).toSeconds());
    }
}
