package pl.krktransit.journeyplanner.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.net.BindException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.support.GenericApplicationContext;

@ExtendWith(OutputCaptureExtension.class)
class StartupFailureLoggingTest {
    private static final String PLANNER_TOKEN = "fake-grpc-token-for-tests";
    private static final String SCHEDULE_TOKEN = "fake-schedule-token-for-tests";
    private static final String STACK_LINE = "(?m)^\\s+at ";

    @Test
    void addressThatCannotBeBoundIsNamedAsTheCauseWithoutAStackTrace(CapturedOutput output) {
        failToStart(application(), "--JOURNEY_PLANNER_GRPC_ADDRESS=192.0.2.1");

        assertThat(output).containsPattern("Application start failed: .*cause: .* reason=.*assign requested address")
                .doesNotContainPattern(STACK_LINE);
        assertNoToken(output);
    }

    @ParameterizedTest
    @CsvSource({
            "JOURNEY_PLANNER_MAXIMUM_TRIPS, journey-planner.maximum-trips",
            "JOURNEY_PLANNER_MAXIMUM_STOP_TIMES, journey-planner.maximum-stop-times",
            "JOURNEY_PLANNER_GRPC_PORT, spring.grpc.server.port",
            "JOURNEY_PLANNER_GRPC_ADDRESS, spring.grpc.server.address"})
    void tokenPutIntoAnotherSettingIsNotPrintedButTheSettingIs(String variable, String property,
                                                             CapturedOutput output) {
        failToStart(application(), "--" + variable + "=[" + PLANNER_TOKEN);
        failToStart(application(), "--" + variable + "=[" + SCHEDULE_TOKEN);

        assertThat(output).contains("property=" + property).doesNotContainPattern(STACK_LINE);
        assertNoToken(output);
    }

    @ParameterizedTest
    @ValueSource(strings = {PLANNER_TOKEN, SCHEDULE_TOKEN})
    void tokenInAnyCauseOfAFailedStartIsNotPrinted(String token, CapturedOutput output) {
        failToStart(failingWith(() -> new IllegalStateException("outer " + token,
                new IllegalArgumentException("nested " + token))));
        failToStart(failingWith(() -> new IllegalStateException("outer " + token,
                new BindException("Address already in use"))));

        assertThat(output).contains("cause: exception=java.lang.IllegalArgumentException at=" + getClass().getName(),
                "reason=Address already in use").doesNotContainPattern(STACK_LINE);
        assertNoToken(output);
    }

    @ParameterizedTest
    @CsvSource({
            "JOURNEY_PLANNER_GRPC_TOKEN, " + PLANNER_TOKEN,
            "JOURNEY_PLANNER_SCHEDULE_TOKEN, " + SCHEDULE_TOKEN})
    void tokenWithATrailingLineBreakRefusesTheStartAndOnlyTheSettingIsNamed(String variable, String token,
                                                                            CapturedOutput output) {
        failToStart(application(), "--JOURNEY_PLANNER_GRPC_PORT=0", "--" + variable + "=" + token + "\n");

        assertThat(output).contains("setting=" + variable).doesNotContain(byteNumbers(token))
                .doesNotContainPattern(STACK_LINE);
        assertNoToken(output);
    }

    @Test
    void missingTokenBeyondLoopbackIsNamedAsTheRefusedSetting(CapturedOutput output) {
        failToStart(application(), "--JOURNEY_PLANNER_GRPC_ADDRESS=0.0.0.0", "--JOURNEY_PLANNER_GRPC_PORT=0",
                "--JOURNEY_PLANNER_GRPC_TOKEN=");

        assertThat(output).contains("setting=JOURNEY_PLANNER_GRPC_TOKEN").doesNotContainPattern(STACK_LINE);
        assertNoToken(output);
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown://fake-host-for-tests:x y", "fake-host-for-tests:x9",
            "static://fake-host-for-tests:x9", "%fake-host-for-tests"})
    void invalidScheduleAddressIsNamedWithoutItsValue(String address, CapturedOutput output) {
        failToStart(application(), "--JOURNEY_PLANNER_GRPC_PORT=0", "--JOURNEY_PLANNER_SCHEDULE_ADDRESS=" + address);

        assertThat(output).contains("setting=JOURNEY_PLANNER_SCHEDULE_ADDRESS")
                .doesNotContain("fake-host-for-tests").doesNotContainPattern(STACK_LINE);
        assertNoToken(output);
    }

    @ParameterizedTest
    @ValueSource(strings = {"00fa4e00c0de00fa4e00c0de", "ZmFrZS10b2tlbg+/fake=="})
    void ordinaryGeneratedTokenStarts(String token) {
        try (var planner = application().run("--JOURNEY_PLANNER_GRPC_PORT=0", "--JOURNEY_PLANNER_GRPC_TOKEN=" + token,
                "--JOURNEY_PLANNER_SCHEDULE_TOKEN=" + token)) {
            assertThat(planner.isRunning()).isTrue();
        }
    }

    @Test
    void failureAfterTheStartIsLoggedOnlyAsClassAndPlace(CapturedOutput output) {
        try (var _ = application().run("--JOURNEY_PLANNER_GRPC_PORT=0")) {
            LoggerFactory.getLogger("io.grpc").warn("later failure", new BindException("characteristic message"));
        }

        assertThat(output).contains("exception=java.net.BindException at=" + getClass().getName())
                .doesNotContain("characteristic message", "reason=").doesNotContainPattern(STACK_LINE);
    }

    private static void failToStart(SpringApplicationBuilder application, String... settings) {
        assertThat(catchThrowable(() -> application.run(settings).close())).isNotNull();
    }

    private static SpringApplicationBuilder failingWith(Supplier<RuntimeException> failure) {
        return application().initializers(context -> ((GenericApplicationContext) context)
                .registerBean("broken", Object.class, () -> {
                    throw failure.get();
                }));
    }

    private static SpringApplicationBuilder application() {
        return new SpringApplicationBuilder(JourneyPlannerApplication.class).properties(
                "JOURNEY_PLANNER_GRPC_TOKEN=" + PLANNER_TOKEN, "JOURNEY_PLANNER_SCHEDULE_TOKEN=" + SCHEDULE_TOKEN);
    }

    private static String byteNumbers(String token) {
        String numbers = Arrays.toString(token.getBytes(StandardCharsets.US_ASCII));
        return numbers.substring(1, numbers.length() - 1);
    }

    private static void assertNoToken(CapturedOutput output) {
        assertThat(output).doesNotContain(PLANNER_TOKEN, SCHEDULE_TOKEN);
    }
}
