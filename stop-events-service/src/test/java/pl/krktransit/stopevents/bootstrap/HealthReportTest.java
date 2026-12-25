package pl.krktransit.stopevents.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import pl.krktransit.stopevents.application.processing.DetectionHealth;
import pl.krktransit.stopevents.application.processing.DetectionSnapshot;
import pl.krktransit.stopevents.application.statistics.StatisticsLoad;
import pl.krktransit.stopevents.domain.source.SourceId;

class HealthReportTest {
    private static final Instant NOW = Instant.parse("2026-12-25T12:00:00Z");

    @Test
    void detectionLineCarriesMinuteCountAndAges() {
        var snapshot = new DetectionSnapshot(42, NOW.minusSeconds(1), NOW.minusSeconds(5), Map.of());

        assertThat(HealthReport.detectionLine(snapshot, NOW))
                .isEqualTo("event=stop_events_health stored_1m=42 last_stored_age_s=5 loop_age_s=1");
    }

    @Test
    void statisticsLineCarriesLoadAndRejections() {
        assertThat(HealthReport.statisticsLine(new StatisticsLoad(3, 8, 2)))
                .isEqualTo("event=statistics_health in_flight=3 max=8 rejected_1m=2");
    }

    @Test
    void detectionHealthCountsStoredEventsPerDrainAndKeepsLastTimes() {
        var source = new SourceId("krakow", "mpk-bus");
        var health = new DetectionHealth(Set.of(source), NOW.minusSeconds(60));
        health.stored(5, NOW.minusSeconds(3));
        health.stored(0, NOW);
        health.consumed(source, NOW.minusSeconds(2));
        health.cycled(NOW);

        var first = health.drain();
        var second = health.drain();

        assertThat(first.stored()).isEqualTo(5);
        assertThat(first.lastStored()).isEqualTo(NOW.minusSeconds(3));
        assertThat(first.lastConsumed()).containsEntry(source, NOW.minusSeconds(2));
        assertThat(second.stored()).isZero();
        assertThat(second.lastCycle()).isEqualTo(NOW);
    }

    @Test
    void sourcesNeverConsumedAreReportedFromTheStart() {
        var unread = new SourceId("krakow", "mpk-tram");
        var health = new DetectionHealth(Set.of(unread), NOW.minusSeconds(600));

        assertThat(health.drain().lastConsumed()).containsExactly(Map.entry(unread, NOW.minusSeconds(600)));
    }
}
