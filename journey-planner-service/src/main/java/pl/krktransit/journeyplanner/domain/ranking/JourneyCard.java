package pl.krktransit.journeyplanner.domain.ranking;

import java.util.List;
import java.util.Objects;
import pl.krktransit.journeyplanner.domain.routing.Journey;

public record JourneyCard(Journey journey, List<Journey> otherDepartures) {
    public JourneyCard {
        Objects.requireNonNull(journey, "journey");
        otherDepartures = List.copyOf(otherDepartures);
    }
}
