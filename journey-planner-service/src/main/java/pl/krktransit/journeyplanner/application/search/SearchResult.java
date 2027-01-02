package pl.krktransit.journeyplanner.application.search;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import pl.krktransit.journeyplanner.domain.ranking.JourneyCard;

public record SearchResult(SearchStatus status, List<JourneyCard> cards, List<Notice> notices,
                           Optional<Instant> snapshotTime, boolean incompleteRange, Optional<SearchedRange> searched,
                           Optional<Interruption> interruption) {
    public SearchResult {
        Objects.requireNonNull(snapshotTime, "snapshotTime");
        Objects.requireNonNull(searched, "searched");
        Objects.requireNonNull(interruption, "interruption");
        cards = List.copyOf(cards);
        notices = List.copyOf(notices);
        if ((status == SearchStatus.OK) == cards.isEmpty()) {
            throw new IllegalArgumentException("a search has cards exactly when its status is OK");
        }
    }

    static SearchResult withoutSearching(SearchStatus status, List<Notice> notices, Optional<Instant> snapshotTime) {
        return new SearchResult(status, List.of(), notices, snapshotTime, false, Optional.empty(), Optional.empty());
    }

    static SearchResult interrupted(Interruption interruption, List<Notice> notices, Optional<Instant> snapshotTime) {
        return new SearchResult(SearchStatus.SEARCH_LIMIT_REACHED, List.of(), notices, snapshotTime, true,
                Optional.empty(), Optional.of(interruption));
    }
}
