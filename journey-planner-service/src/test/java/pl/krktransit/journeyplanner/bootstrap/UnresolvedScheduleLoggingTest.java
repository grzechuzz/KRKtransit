package pl.krktransit.journeyplanner.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.grpc.NameResolverRegistry;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import pl.krktransit.journeyplanner.support.FailingNameResolver;

@ExtendWith(OutputCaptureExtension.class)
class UnresolvedScheduleLoggingTest {
    private final FailingNameResolver resolver = new FailingNameResolver();

    @BeforeEach
    void registerResolver() {
        NameResolverRegistry.getDefaultRegistry().register(resolver);
    }

    @AfterEach
    void removeResolver() {
        NameResolverRegistry.getDefaultRegistry().deregister(resolver);
    }

    @Test
    void unresolvedScheduleNameIsReportedOnlyAsAFailedRefresh(CapturedOutput output) {
        try (var _ = new SpringApplicationBuilder(JourneyPlannerApplication.class).run(
                "--JOURNEY_PLANNER_GRPC_PORT=0", "--JOURNEY_PLANNER_SCHEDULE_ADDRESS=" + FailingNameResolver.ADDRESS)) {
            await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(output)
                    .contains("Timetable refresh failed: stage=LISTING", "read=LIST", "code=UNAVAILABLE"));
        }

        assertThat(output).doesNotContain(FailingNameResolver.MESSAGE).doesNotContainPattern("(?m)^\\s+at ");
    }
}
