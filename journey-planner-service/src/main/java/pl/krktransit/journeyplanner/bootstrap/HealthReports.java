package pl.krktransit.journeyplanner.bootstrap;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import pl.krktransit.journeyplanner.application.timetable.FailureSite;

final class HealthReports implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(HealthReports.class.getName());
    private final Supplier<List<String>> report;
    private final Duration interval;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("health-report").daemon().factory());

    HealthReports(Supplier<List<String>> report, Duration interval) {
        this.report = report;
        this.interval = interval;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        scheduler.scheduleAtFixedRate(this::publish, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void publish() {
        try {
            report.get().forEach(line -> LOG.log(System.Logger.Level.INFO, line));
        } catch (RuntimeException | Error failure) {
            FailureSite site = FailureSite.of(failure);
            LOG.log(System.Logger.Level.WARNING,
                    "Health report failed: exception=" + site.type() + " at=" + site.place());
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
