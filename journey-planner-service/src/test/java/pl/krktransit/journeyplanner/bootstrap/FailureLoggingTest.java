package pl.krktransit.journeyplanner.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.support.RecordedLog;

class FailureLoggingTest {
    private static final String SECRET = "characteristic message";
    private static final String PLACE = " at=" + FailureLoggingTest.class.getName();

    @Test
    void loggedExceptionIsWrittenAsClassesAndPlaces() {
        var failure = new IllegalStateException(SECRET, new IllegalArgumentException(SECRET));
        var event = new LoggingEvent("", new LoggerContext().getLogger("io.grpc"), Level.WARN, "failed", failure,
                new Object[0]);

        assertThat(new FailureSiteConverter().convert(event)).contains("exception=java.lang.IllegalStateException"
                + PLACE, "cause: exception=java.lang.IllegalArgumentException" + PLACE).doesNotContain(SECRET);
    }

    @Test
    void uncaughtFailureOfAThreadIsLoggedWithoutItsMessage() {
        try (var log = new RecordedLog()) {
            JourneyPlannerApplication.logUncaught(Thread.currentThread(), new AssertionError(SECRET));

            assertThat(log.text()).contains("exception=java.lang.AssertionError" + PLACE).doesNotContain(SECRET);
        }
    }
}
