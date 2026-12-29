package pl.krktransit.schedule.domain.linepattern;

import java.util.Objects;
import pl.krktransit.schedule.domain.schedule.BoardingType;

public record PatternStop(int sequence, String stopId, BoardingType pickup, BoardingType dropOff) {
    public PatternStop {
        Objects.requireNonNull(stopId, "stopId");
        Objects.requireNonNull(pickup, "pickup");
        Objects.requireNonNull(dropOff, "dropOff");
    }
}
