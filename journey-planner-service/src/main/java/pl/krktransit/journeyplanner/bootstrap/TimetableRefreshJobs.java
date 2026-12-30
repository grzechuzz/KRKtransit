package pl.krktransit.journeyplanner.bootstrap;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import pl.krktransit.journeyplanner.application.timetable.FailureSite;

final class TimetableRefreshJobs implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(TimetableRefreshJobs.class.getName());
    private static final Duration CLOSING = Duration.ofSeconds(5);
    private final Runnable cycle;
    private final Duration interval;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("timetable-refresh").daemon().factory());

    TimetableRefreshJobs(Runnable cycle, Duration interval) {
        this.cycle = cycle;
        this.interval = interval;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        scheduler.scheduleWithFixedDelay(this::refresh, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void refresh() {
        try {
            cycle.run();
        } catch (RuntimeException | Error failure) {
            FailureSite site = FailureSite.of(failure);
            LOG.log(System.Logger.Level.ERROR,
                    "Timetable refresh ended: exception=" + site.type() + " at=" + site.place());
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
        try {
            scheduler.awaitTermination(CLOSING.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }
}
