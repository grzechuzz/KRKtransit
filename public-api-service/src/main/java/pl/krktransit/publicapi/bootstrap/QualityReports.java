package pl.krktransit.publicapi.bootstrap;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import pl.krktransit.publicapi.application.quality.QualitySampler;

final class QualityReports implements AutoCloseable {
    static final Duration WINDOW = Duration.ofMinutes(5);
    private static final System.Logger LOG = System.getLogger(QualityReports.class.getName());
    private final QualitySampler sampler;
    private final boolean enabled;
    private final Duration interval;
    private final ScheduledExecutorService sampling = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("prediction-quality").daemon().factory());
    private final ScheduledExecutorService reporting = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("prediction-quality-report").daemon().factory());
    private boolean failing;

    QualityReports(QualitySampler sampler, boolean enabled, Duration interval) {
        this.sampler = sampler;
        this.enabled = enabled;
        this.interval = interval;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        if (!enabled) return;
        sampling.scheduleWithFixedDelay(this::sample, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
        reporting.scheduleAtFixedRate(this::publish, WINDOW.toMillis(), WINDOW.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void sample() {
        try {
            sampler.cycle();
            recovered();
        } catch (RuntimeException failure) {
            failed(failure);
        }
    }

    private void publish() {
        try {
            QualityLines.format(sampler.drain()).forEach(line -> LOG.log(System.Logger.Level.INFO, line));
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "Prediction quality report failed: " + failure.getClass().getSimpleName());
        }
    }

    private void recovered() {
        if (!failing) return;
        failing = false;
        LOG.log(System.Logger.Level.INFO, "Prediction quality sampling works again");
    }

    private void failed(RuntimeException failure) {
        if (failing) return;
        failing = true;
        LOG.log(System.Logger.Level.WARNING, "Prediction quality sampling failed: " + failure.getClass().getSimpleName());
    }

    @Override
    public void close() {
        sampling.shutdownNow();
        reporting.shutdownNow();
    }
}
