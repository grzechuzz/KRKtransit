package pl.krktransit.journeyplanner.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import pl.krktransit.journeyplanner.support.RecordedLog;

@Timeout(30)
class TimetableRefreshJobsTest {
    private static final String SECRET = "characteristic message";

    @Test
    void cycleThatFailsIsLoggedWithoutItsMessageAndTheNextOneStillRuns() throws InterruptedException {
        var cycles = new Semaphore(0);
        try (var log = new RecordedLog(); var jobs = new TimetableRefreshJobs(() -> {
            cycles.release();
            throw new AssertionError(SECRET);
        }, Duration.ofMillis(10))) {
            jobs.start();

            assertThat(cycles.tryAcquire(3, 10, TimeUnit.SECONDS)).isTrue();
            assertThat(log.text()).contains("java.lang.AssertionError at=" + getClass().getName())
                    .doesNotContain(SECRET);
        }
    }

    @Test
    void closingInterruptsTheRunningCycleAndWaitsForItsEnd() throws InterruptedException {
        var running = new CountDownLatch(1);
        var ended = new AtomicBoolean();
        var jobs = new TimetableRefreshJobs(() -> {
            running.countDown();
            try {
                Thread.sleep(Duration.ofSeconds(20));
            } catch (InterruptedException _) {
                ended.set(true);
            }
        }, Duration.ofHours(1));
        jobs.start();
        assertThat(running.await(10, TimeUnit.SECONDS)).isTrue();

        jobs.close();

        assertThat(ended).isTrue();
    }
}
