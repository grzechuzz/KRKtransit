package pl.krktransit.journeyplanner.application.search;

import java.time.LocalDate;
import java.util.Objects;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;

public record Notice(Type type, FeedId feed, LocalDate serviceDate) {
    public enum Type { CARRIER_WITHOUT_TRIPS, CARRIER_NOT_COVERED, CARRIER_TIMETABLE_UNAVAILABLE }

    public Notice {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(feed, "feed");
        Objects.requireNonNull(serviceDate, "serviceDate");
    }
}
