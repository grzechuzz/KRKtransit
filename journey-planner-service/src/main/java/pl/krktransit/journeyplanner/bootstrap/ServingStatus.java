package pl.krktransit.journeyplanner.bootstrap;

import io.grpc.health.v1.HealthCheckResponse;
import io.grpc.protobuf.services.HealthStatusManager;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import pl.krktransit.journeyplanner.application.timetable.CurrentTimetable;
import pl.krktransit.journeyplanner.application.timetable.FailureSite;
import pl.krktransit.journeyplanner.application.timetable.Readiness;

final class ServingStatus implements AutoCloseable {
    static final Duration INTERVAL = Duration.ofSeconds(30);
    private static final System.Logger LOG = System.getLogger(ServingStatus.class.getName());
    private final Readiness readiness;
    private final HealthStatusManager health;
    private final String service;
    private final Duration interval;
    private final ScheduledExecutorService scheduler = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().name("readiness").daemon().factory(), new ThreadPoolExecutor.DiscardPolicy());
    private volatile Readiness.Assessment latest = Readiness.Assessment.NOTHING;

    ServingStatus(Readiness readiness, CurrentTimetable current, HealthStatusManager health, String service,
                  Duration interval) {
        this.readiness = Objects.requireNonNull(readiness, "readiness");
        this.health = Objects.requireNonNull(health, "health");
        this.service = Objects.requireNonNull(service, "service");
        this.interval = Objects.requireNonNull(interval, "interval");
        show(latest);
        current.onReplacement(() -> scheduler.execute(this::evaluate));
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        scheduler.scheduleAtFixedRate(this::evaluate, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    Readiness.Assessment latest() {
        return latest;
    }

    private void evaluate() {
        try {
            latest = readiness.assess();
            show(latest);
        } catch (RuntimeException | Error failure) {
            FailureSite site = FailureSite.of(failure);
            LOG.log(System.Logger.Level.WARNING,
                    "Readiness evaluation failed: exception=" + site.type() + " at=" + site.place());
        }
    }

    private void show(Readiness.Assessment assessment) {
        health.setStatus(service, assessment.serving() ? HealthCheckResponse.ServingStatus.SERVING
                : HealthCheckResponse.ServingStatus.NOT_SERVING);
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
