package pl.krktransit.journeyplanner.domain.timetable;

import java.util.Objects;
import java.util.OptionalInt;

public record StopVisit(int stopSequence, Stop stop, BoardingRule boarding, BoardingRule alighting) {
    public StopVisit {
        Objects.requireNonNull(stop, "stop");
        Objects.requireNonNull(boarding, "boarding");
        Objects.requireNonNull(alighting, "alighting");
    }

    public static StopVisit of(int stopSequence, Stop stop, OptionalInt pickupType, OptionalInt dropOffType) {
        return new StopVisit(stopSequence, stop, BoardingRule.ofType(pickupType), BoardingRule.ofType(dropOffType));
    }
}
