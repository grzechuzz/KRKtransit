package pl.krktransit.journeyplanner.domain.ranking;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;

final class ShortTransferRule {
    private static final Duration MARGIN = Duration.ofMinutes(5);

    private final TransferPolicy transfers;

    ShortTransferRule(TransferPolicy transfers) {
        this.transfers = transfers;
    }

    List<Journey> apply(List<Journey> ranked, SearchMode mode) {
        if (ranked.isEmpty() || !hasShortTransfer(ranked.getFirst())) {
            return ranked;
        }
        Journey leader = ranked.getFirst();
        return ranked.stream()
                .filter(journey -> !hasShortTransfer(journey) && isCloseEnough(journey, leader, mode))
                .findFirst()
                .map(replacement -> movedToFront(ranked, replacement))
                .orElse(ranked);
    }

    private boolean hasShortTransfer(Journey journey) {
        for (int index = 1; index < journey.rides().size(); index++) {
            Duration slack = transfers.slack(journey.rides().get(index - 1).arrival(),
                    journey.rides().get(index).departure());
            if (transfers.isShort(slack)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCloseEnough(Journey journey, Journey leader, SearchMode mode) {
        Duration loss = switch (mode) {
            case DEPART_AT -> Duration.between(leader.arrival(), journey.arrival());
            case ARRIVE_BY -> Duration.between(journey.departure(), leader.departure());
        };
        return loss.compareTo(MARGIN) <= 0;
    }

    private static List<Journey> movedToFront(List<Journey> ranked, Journey promoted) {
        List<Journey> reordered = new ArrayList<>(ranked);
        reordered.remove(promoted);
        reordered.addFirst(promoted);
        return reordered;
    }
}
