package pl.krktransit.journeyplanner.application.search;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import pl.krktransit.journeyplanner.application.timetable.CurrentTimetable;
import pl.krktransit.journeyplanner.application.timetable.TimetableSnapshot;
import pl.krktransit.journeyplanner.domain.ranking.JourneyCards;
import pl.krktransit.journeyplanner.domain.routing.RoutingPolicy;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;

public final class JourneySearch {
    private final List<FeedId> feeds;
    private final CurrentTimetable current;
    private final RoutingPolicy policy;
    private final JourneyCards cards;
    private final Clock clock;

    public JourneySearch(List<FeedId> feeds, CurrentTimetable current, RoutingPolicy policy,
                         TransferPolicy transfers, Clock clock) {
        this.feeds = List.copyOf(feeds);
        this.current = Objects.requireNonNull(current, "current");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.cards = new JourneyCards(transfers);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public SearchResult search(SearchRequest request, SearchBudget budget) {
        Optional<TimetableSnapshot> snapshot = current.snapshot();
        SearchRange range = new SearchRange(request.mode(), request.time(), policy);
        Notices notices = new Notices(feeds, snapshot, range.touchedDates(), range.dayOfNightTrips());
        Optional<Interruption> interruption = budget.interruption();
        if (interruption.isPresent()) {
            return SearchResult.interrupted(interruption.get(), notices.ofUnavailableTimetables(),
                    notices.snapshotTime());
        }
        LocalDate today = ServiceDay.onLocalDateOf(clock.instant()).date();
        Optional<TimetableSnapshot> usable = snapshot.filter(loaded -> reaches(loaded, today));
        if (usable.isEmpty()) {
            return refused(SearchStatus.TIMETABLE_UNAVAILABLE, notices);
        }
        SnapshotSearch search = new SnapshotSearch(usable.get(), request, range, notices, budget, cards);
        return EndpointStops.of(usable.get().timetable(), request)
                .map(stops -> search.between(stops, today))
                .orElseGet(() -> refused(SearchStatus.NO_WALKING_ACCESS, notices));
    }

    private static boolean reaches(TimetableSnapshot snapshot, LocalDate today) {
        return snapshot.lastLoadedDate().filter(last -> !last.isBefore(today)).isPresent();
    }

    private static SearchResult refused(SearchStatus status, Notices notices) {
        return SearchResult.withoutSearching(status, notices.ofUnavailableTimetables(), notices.snapshotTime());
    }
}
