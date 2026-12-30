package pl.krktransit.journeyplanner.application.search;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import pl.krktransit.journeyplanner.application.search.Notice.Type;
import pl.krktransit.journeyplanner.application.timetable.DayState;
import pl.krktransit.journeyplanner.application.timetable.FeedTimetable;
import pl.krktransit.journeyplanner.application.timetable.TimetableSnapshot;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;

record Notices(List<FeedId> feeds, Optional<TimetableSnapshot> snapshot, List<LocalDate> dates,
               Optional<LocalDate> dayOfNightTrips) {
    List<Notice> all() {
        return feeds.stream().flatMap(feed -> Stream.concat(missingNightTrips(feed), onDates(feed))).toList();
    }

    List<Notice> ofUnavailableTimetables() {
        return all().stream().filter(Notices::isUnavailable).toList();
    }

    Optional<Instant> snapshotTime() {
        return snapshot.map(TimetableSnapshot::builtAt);
    }

    private Stream<Notice> missingNightTrips(FeedId feed) {
        return dayOfNightTrips.flatMap(date -> notice(feed, date)).filter(Notices::isUnavailable).stream();
    }

    private Stream<Notice> onDates(FeedId feed) {
        return dates.stream().flatMap(date -> notice(feed, date).stream());
    }

    private static boolean isUnavailable(Notice notice) {
        return notice.type() == Type.CARRIER_TIMETABLE_UNAVAILABLE;
    }

    private Optional<Notice> notice(FeedId feed, LocalDate date) {
        Optional<FeedTimetable> carrier = snapshot.map(working -> working.carriers().get(feed));
        Optional<Type> type = carrier.isEmpty()
                ? Optional.of(Type.CARRIER_TIMETABLE_UNAVAILABLE)
                : carrier.map(working -> working.days().days().get(date)).flatMap(day -> typeOf(day.state()));
        return type.map(found -> new Notice(found, feed, date));
    }

    private static Optional<Type> typeOf(DayState state) {
        return switch (state) {
            case WITH_TRIPS -> Optional.empty();
            case WITHOUT_TRIPS -> Optional.of(Type.CARRIER_WITHOUT_TRIPS);
            case NOT_COVERED -> Optional.of(Type.CARRIER_NOT_COVERED);
            case NOT_LOADED -> Optional.of(Type.CARRIER_TIMETABLE_UNAVAILABLE);
        };
    }
}
