package pl.krktransit.journeyplanner.application.search;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import pl.krktransit.journeyplanner.application.port.RoutingView;
import pl.krktransit.journeyplanner.application.timetable.DayState;
import pl.krktransit.journeyplanner.application.timetable.LoadedDays;
import pl.krktransit.journeyplanner.application.timetable.TimetableSnapshot;
import pl.krktransit.journeyplanner.domain.ranking.JourneyCard;
import pl.krktransit.journeyplanner.domain.ranking.JourneyCards;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.RoutingPolicy;

record SnapshotSearch(TimetableSnapshot snapshot, SearchRequest request, SearchRange range, Notices notices,
                      SearchBudget budget, JourneyCards cards) {
    SearchResult between(EndpointStops stops, LocalDate today) {
        return obstacle(stops, today)
                .map(status -> SearchResult.withoutSearching(status, notices.all(), notices.snapshotTime()))
                .orElseGet(() -> searchSlices(stops));
    }

    private Optional<SearchStatus> obstacle(EndpointStops stops, LocalDate today) {
        if (!isDateInRange(today)) {
            return Optional.of(SearchStatus.DATE_OUT_OF_RANGE);
        }
        boolean timetableIsComplete = notices.ofUnavailableTimetables().isEmpty();
        if (!stops.areKnown() && !timetableIsComplete) {
            return Optional.of(SearchStatus.NO_CONNECTION_IN_RANGE);
        }
        requireSeparateKnownStops(stops);
        return timetableIsComplete && !stops.areServed(snapshot.access())
                ? Optional.of(SearchStatus.STOP_NOT_SERVED) : Optional.empty();
    }

    private boolean isDateInRange(LocalDate today) {
        LocalDate date = range.requestedDate();
        return !date.isBefore(today) && !date.isAfter(lastDay())
                && snapshot.carriers().values().stream().anyMatch(carrier -> covers(carrier.days(), date));
    }

    private LocalDate lastDay() {
        return snapshot.lastLoadedDate().orElseThrow();
    }

    private static boolean covers(LoadedDays days, LocalDate date) {
        LoadedDays.Day day = days.days().get(date);
        return day != null && day.state() != DayState.NOT_COVERED;
    }

    private static void requireSeparateKnownStops(EndpointStops stops) {
        if (!stops.areKnown()) {
            throw new SearchRejected(SearchRejected.Reason.UNKNOWN_STOP);
        }
        if (stops.overlap()) {
            throw new SearchRejected(SearchRejected.Reason.SAME_ORIGIN_AND_DESTINATION);
        }
    }

    private SearchResult searchSlices(EndpointStops stops) {
        List<Instant> slices = range.slicesStartingBy(lastDay());
        List<Journey> found = new ArrayList<>();
        for (int searched = 0; searched < slices.size(); searched++) {
            Optional<Interruption> interruption = budget.interruption();
            if (interruption.isPresent()) {
                return result(found, searched, interruption);
            }
            found.addAll(searchSlice(stops, slices.get(searched)));
        }
        return result(found, slices.size(), Optional.empty());
    }

    private List<Journey> searchSlice(EndpointStops stops, Instant moment) {
        RoutingView routing = snapshot.routing().orElseThrow();
        RoutingPolicy policy = range.policy();
        return routing.search(request.mode(), stops.origins(), stops.destinations(), moment, policy.slice(),
                request.maximumTransfers(), policy.maximumJourney());
    }

    private SearchResult result(List<Journey> found, int searched, Optional<Interruption> interruption) {
        List<JourneyCard> proposals = cards.of(found, request.preference(), request.mode());
        return new SearchResult(status(proposals, interruption.isPresent()), proposals, notices.all(),
                notices.snapshotTime(), !range.isCompleteAfter(searched), range.covering(searched), interruption);
    }

    private static SearchStatus status(List<JourneyCard> proposals, boolean interrupted) {
        if (!proposals.isEmpty()) {
            return SearchStatus.OK;
        }
        return interrupted ? SearchStatus.SEARCH_LIMIT_REACHED : SearchStatus.NO_CONNECTION_IN_RANGE;
    }
}
