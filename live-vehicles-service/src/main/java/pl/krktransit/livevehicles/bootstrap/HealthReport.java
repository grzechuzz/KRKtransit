package pl.krktransit.livevehicles.bootstrap;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import pl.krktransit.livevehicles.application.ProjectionHealth;
import pl.krktransit.livevehicles.application.VehiclePositions;
import pl.krktransit.livevehicles.domain.SourceId;
import pl.krktransit.livevehicles.domain.VehiclePosition;

final class HealthReport {
    private final ProjectionHealth health;
    private final VehiclePositions positions;
    private final Clock clock;

    HealthReport(ProjectionHealth health, VehiclePositions positions, Clock clock) {
        this.health = health;
        this.positions = positions;
        this.clock = clock;
    }

    List<String> lines() {
        var now = clock.instant();
        return lines(health.lastCycle(), health.lastConsumed(), activeVehicles(now), now);
    }

    private Map<String, Long> activeVehicles(Instant now) {
        return positions.snapshot(now).stream().collect(Collectors.groupingBy(
                (VehiclePosition position) -> position.source().toString(), TreeMap::new, Collectors.counting()));
    }

    static List<String> lines(Instant lastCycle, Map<SourceId, Instant> lastConsumed, Map<String, Long> active,
                              Instant now) {
        var lines = new ArrayList<String>();
        lines.add("event=projection_health loop_age_s=" + age(lastCycle, now));
        lastConsumed.entrySet().stream().sorted(Comparator.comparing(entry -> entry.getKey().toString()))
                .forEach(entry -> lines.add("event=stream_health source=" + entry.getKey()
                        + " last_consumed_age_s=" + age(entry.getValue(), now)));
        active.forEach((source, count) ->
                lines.add("event=live_vehicles_health source=" + source + " active_vehicles=" + count));
        return lines;
    }

    private static long age(Instant since, Instant now) {
        return Duration.between(since, now).toSeconds();
    }
}
