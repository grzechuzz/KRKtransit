package pl.krktransit.livevehicles.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import pl.krktransit.livevehicles.application.ProjectionHealth;
import pl.krktransit.livevehicles.domain.SourceId;

class HealthReportTest {
    private static final Instant NOW = Instant.parse("2026-12-25T12:00:00Z");

    @Test
    void reportsLoopAgeConsumptionPerSourceAndActiveVehicles() {
        var consumed = Map.of(new SourceId("krakow", "mpk-tram"), NOW.minusSeconds(3),
                new SourceId("krakow", "mpk-bus"), NOW.minusSeconds(2));
        var active = new TreeMap<>(Map.of("krakow:mpk-bus", 412L, "krakow:mpk-tram", 120L));

        assertThat(HealthReport.lines(NOW.minusSeconds(1), consumed, active, NOW)).containsExactly(
                "event=projection_health loop_age_s=1",
                "event=stream_health source=krakow:mpk-bus last_consumed_age_s=2",
                "event=stream_health source=krakow:mpk-tram last_consumed_age_s=3",
                "event=live_vehicles_health source=krakow:mpk-bus active_vehicles=412",
                "event=live_vehicles_health source=krakow:mpk-tram active_vehicles=120");
    }

    @Test
    void sourcesNeverConsumedAreReportedFromTheStart() {
        var unread = new SourceId("krakow", "mpk-tram");
        var health = new ProjectionHealth(Set.of(unread), NOW.minusSeconds(600));

        assertThat(health.lastConsumed()).containsExactly(Map.entry(unread, NOW.minusSeconds(600)));
    }
}
