package pl.krktransit.journeyplanner.application.timetable;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import pl.krktransit.journeyplanner.application.port.RoutingView;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;

public record TimetableSnapshot(List<FeedId> feeds, Map<FeedId, FeedTimetable> carriers, Timetable timetable,
                                Optional<RoutingView> routing, StopAccess access, Instant builtAt) {
    public TimetableSnapshot {
        Objects.requireNonNull(timetable, "timetable");
        Objects.requireNonNull(access, "access");
        Objects.requireNonNull(builtAt, "builtAt");
        feeds = List.copyOf(feeds);
        carriers = Collections.unmodifiableMap(new LinkedHashMap<>(carriers));
        if (routing.isPresent() == carriers.isEmpty()) {
            throw new IllegalArgumentException("a snapshot has a routing view exactly when a carrier works");
        }
    }

    public List<FeedId> unavailable() {
        return feeds.stream().filter(feed -> !carriers.containsKey(feed)).toList();
    }

    public Optional<LocalDate> lastLoadedDate() {
        return carriers.values().stream().map(carrier -> carrier.days().loadedDates()).flatMap(Collection::stream)
                .max(Comparator.naturalOrder());
    }
}
