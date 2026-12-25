package pl.krktransit.publicapi.application.quality;

import java.time.Duration;
import java.util.Set;

public record QualitySettings(String cityId, Set<String> lines, int maximumTripsPerCycle, int maximumPending,
                              Duration maximumAge, Duration lookback, Duration maximumCycle) {
    public QualitySettings { lines = Set.copyOf(lines); }
}
