package pl.krktransit.stopevents.bootstrap;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import pl.krktransit.stopevents.application.processing.DetectionHealth;
import pl.krktransit.stopevents.application.processing.DetectionSnapshot;
import pl.krktransit.stopevents.application.statistics.StatisticsLoad;
import pl.krktransit.stopevents.application.statistics.StatisticsQueries;

final class HealthReport {
    private final DetectionHealth detection;
    private final StatisticsQueries statistics;
    private final Map<String, HikariDataSource> pools;
    private final Clock clock;

    HealthReport(DetectionHealth detection, StatisticsQueries statistics, Map<String, HikariDataSource> pools,
                 Clock clock) {
        this.detection = detection;
        this.statistics = statistics;
        this.pools = Map.copyOf(pools);
        this.clock = clock;
    }

    List<String> lines() {
        var now = clock.instant();
        var snapshot = detection.drain();
        var lines = new ArrayList<String>();
        lines.add(detectionLine(snapshot, now));
        lines.addAll(consumptionLines(snapshot, now));
        lines.add(statisticsLine(statistics.drainLoad()));
        lines.addAll(poolLines());
        return lines;
    }

    private static List<String> consumptionLines(DetectionSnapshot snapshot, Instant now) {
        return snapshot.lastConsumed().entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().toString()))
                .map(entry -> "event=stream_health source=" + entry.getKey()
                        + " last_consumed_age_s=" + age(entry.getValue(), now))
                .toList();
    }

    private List<String> poolLines() {
        return pools.keySet().stream().sorted()
                .flatMap(pool -> PoolHealthLine.format(pool, pools.get(pool)).stream())
                .toList();
    }

    static String detectionLine(DetectionSnapshot snapshot, Instant now) {
        return "event=stop_events_health stored_1m=" + snapshot.stored()
                + " last_stored_age_s=" + age(snapshot.lastStored(), now)
                + " loop_age_s=" + age(snapshot.lastCycle(), now);
    }

    static String statisticsLine(StatisticsLoad load) {
        return "event=statistics_health in_flight=" + load.inFlight() + " max=" + load.maximum()
                + " rejected_1m=" + load.rejected();
    }

    private static long age(Instant since, Instant now) {
        return Duration.between(since, now).toSeconds();
    }
}
