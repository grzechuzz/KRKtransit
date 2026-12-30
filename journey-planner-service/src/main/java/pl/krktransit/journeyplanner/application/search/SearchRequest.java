package pl.krktransit.journeyplanner.application.search;

import java.time.Instant;
import java.util.Objects;
import pl.krktransit.journeyplanner.domain.ranking.Preference;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;

public record SearchRequest(SearchEndpoint origin, SearchEndpoint destination, Instant time, SearchMode mode,
                            int maximumTransfers, Preference preference) {
    public SearchRequest {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(preference, "preference");
        if (maximumTransfers < 0) {
            throw new IllegalArgumentException("maximum transfers must not be negative");
        }
    }
}
