package pl.krktransit.journeyplanner.application.search;

import java.util.Objects;
import pl.krktransit.journeyplanner.domain.timetable.GeoPoint;

public sealed interface SearchEndpoint {
    record StopCode(String code) implements SearchEndpoint {
        public StopCode {
            Objects.requireNonNull(code, "code");
        }
    }

    record StopGroup(String group) implements SearchEndpoint {
        public StopGroup {
            Objects.requireNonNull(group, "group");
        }
    }

    record Point(GeoPoint location) implements SearchEndpoint {
        public Point {
            Objects.requireNonNull(location, "location");
        }
    }
}
