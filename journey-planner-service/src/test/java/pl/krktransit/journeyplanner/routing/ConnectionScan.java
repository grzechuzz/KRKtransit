package pl.krktransit.journeyplanner.routing;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.timetable.StopKey;

public final class ConnectionScan {
    private final ConnectionNetwork network;
    private final Duration minimumTransfer;

    public record Option(Instant departure, Instant arrival, int rides) {
    }

    public record Answer(Set<Option> journeys, Set<Option> beatenFromOutside) {
    }

    public ConnectionScan(ConnectionNetwork network, Duration minimumTransfer) {
        if (!minimumTransfer.isPositive()) {
            throw new IllegalArgumentException("scan needs a positive minimum transfer");
        }
        this.network = network;
        this.minimumTransfer = minimumTransfer;
    }

    public Answer search(SearchMode mode, Set<StopKey> origins, Set<StopKey> destinations, Instant moment,
                         Duration range, int maximumTransfers, Duration maximumJourney) {
        Duration clock = network.sinceOrigin(moment);
        return switch (mode) {
            case DEPART_AT -> answer(mode, new ScanTask(network.forward(), network.vehicles(), network.marked(origins),
                    network.marked(destinations), maximumTransfers + 1, minimumTransfer.toSeconds(),
                    maximumJourney.toSeconds()), wholeSecondFrom(clock), range);
            case ARRIVE_BY -> answer(mode, new ScanTask(network.backward(), network.vehicles(),
                    network.marked(destinations), network.marked(origins), maximumTransfers + 1,
                    minimumTransfer.toSeconds(), maximumJourney.toSeconds()), wholeSecondFrom(clock.negated()), range);
        };
    }

    private Answer answer(SearchMode mode, ScanTask task, long first, Duration range) {
        long end = first + range.toSeconds();
        List<ScanTask.Found> inside = new ArrayList<>();
        task.startsBetween(first, end).forEach(start -> inside.addAll(task.journeysStartingBetween(start, start + 1)));
        List<ScanTask.Found> outside = task.journeysStartingBetween(end, Long.MAX_VALUE);
        List<ScanTask.Found> best = inside.stream().filter(isBeatenByAny(inside).negate()).toList();
        return new Answer(options(mode, best), options(mode, best.stream().filter(isBeatenByAny(outside)).toList()));
    }

    private static Predicate<ScanTask.Found> isBeatenByAny(List<ScanTask.Found> rivals) {
        return found -> rivals.stream().anyMatch(rival -> !rival.equals(found) && rival.isAsGoodAs(found));
    }

    private Set<Option> options(SearchMode mode, List<ScanTask.Found> journeys) {
        return journeys.stream().map(found -> switch (mode) {
            case DEPART_AT -> new Option(network.at(found.start()), network.at(found.finish()), found.rides());
            case ARRIVE_BY -> new Option(network.at(-found.finish()), network.at(-found.start()), found.rides());
        }).collect(Collectors.toUnmodifiableSet());
    }

    private static long wholeSecondFrom(Duration clock) {
        return clock.getNano() == 0 ? clock.getSeconds() : clock.getSeconds() + 1;
    }
}
