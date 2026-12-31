package pl.krktransit.journeyplanner.domain.ranking;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Collectors;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;

public final class JourneyCards {
    private static final int MAXIMUM_CARDS = 5;
    private static final int MAXIMUM_OTHER_DEPARTURES = 3;

    private final ShortTransferRule shortTransfers;

    public JourneyCards(TransferPolicy transfers) {
        shortTransfers = new ShortTransferRule(transfers);
    }

    public List<JourneyCard> of(Collection<Journey> journeys, Preference preference, SearchMode mode) {
        List<Journey> ranked = journeys.stream().sorted(JourneyOrder.of(preference, mode)).toList();
        return shortTransfers.apply(ranked, mode).stream()
                .collect(Collectors.groupingBy(CardKey::of, LinkedHashMap::new, Collectors.toList()))
                .values().stream()
                .limit(MAXIMUM_CARDS)
                .map(JourneyCards::card)
                .toList();
    }

    private static JourneyCard card(List<Journey> group) {
        List<Journey> others = group.stream()
                .skip(1)
                .limit(MAXIMUM_OTHER_DEPARTURES)
                .sorted(Comparator.comparing(Journey::departure))
                .toList();
        return new JourneyCard(group.getFirst(), others);
    }
}
