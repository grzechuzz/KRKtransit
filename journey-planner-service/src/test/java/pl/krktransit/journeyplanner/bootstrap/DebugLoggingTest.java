package pl.krktransit.journeyplanner.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static pl.krktransit.journeyplanner.support.RunningPlanner.at;
import static pl.krktransit.journeyplanner.support.RunningPlanner.request;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import pl.krktransit.journeyplanner.support.RunningPlanner;

@ExtendWith(OutputCaptureExtension.class)
class DebugLoggingTest {
    private static final String STOP = "fake-origin-stop";

    @ParameterizedTest
    @ValueSource(strings = {"root=TRACE", "io.grpc=TRACE"})
    void detailedLoggingPrintsNeitherTokensNorRequests(String level, CapturedOutput output) {
        try (var planner = new RunningPlanner().start("--logging.level." + level,
                "--JOURNEY_PLANNER_GRPC_TOKEN=" + RunningPlanner.TOKEN,
                "--JOURNEY_PLANNER_SCHEDULE_TOKEN=" + RunningPlanner.SCHEDULE_TOKEN)) {
            await().atMost(Duration.ofSeconds(20)).until(() -> !planner.schedule.requests().isEmpty());
            var client = planner.client(RunningPlanner.TOKEN);
            assertThat(client.searchJourneys(request(STOP, STOP, at("12:00")))).isNotNull();
        }

        assertThat(output).contains("DEBUG").doesNotContain(RunningPlanner.TOKEN, RunningPlanner.SCHEDULE_TOKEN, STOP,
                hexadecimal(RunningPlanner.TOKEN), hexadecimal(RunningPlanner.SCHEDULE_TOKEN), hexadecimal(STOP));
    }

    private static String hexadecimal(String text) {
        return HexFormat.of().formatHex(text.getBytes(StandardCharsets.US_ASCII));
    }
}
