package pl.krktransit.journeyplanner.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.Banner;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import pl.krktransit.journeyplanner.application.timetable.TimetableLimits;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class JourneyPlannerPropertiesTest {
    private static final String PLANNER_TOKEN = "planner-sensitive-token";
    private static final String SCHEDULE_TOKEN = "schedule-sensitive-token";
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(PropertiesOnly.class);

    @Test
    void defaultsAreLocalAndLimited() {
        context.run(application -> {
            var properties = application.getBean(JourneyPlannerProperties.class);
            Environment environment = application.getEnvironment();

            assertThat(properties.feedIds()).isEqualTo(List.of(SyntheticTimetable.BUS, SyntheticTimetable.MOBILIS,
                    SyntheticTimetable.TRAM));
            assertThat(properties.limits()).isEqualTo(TimetableLimits.STANDARD);
            assertThat(properties.refreshInterval()).isEqualTo(Duration.ofSeconds(30));
            assertThat(properties.grpcToken()).isEmpty();
            assertThat(properties.schedule().token()).isEmpty();
            assertThat(environment.getProperty("spring.grpc.server.address")).isEqualTo("127.0.0.1");
            assertThat(environment.getProperty("spring.grpc.server.port")).isEqualTo("9094");
        });
    }

    @Test
    void bothTokensAreUsableButNeverPrinted() {
        context.withPropertyValues("JOURNEY_PLANNER_GRPC_TOKEN=" + PLANNER_TOKEN,
                "JOURNEY_PLANNER_SCHEDULE_TOKEN=" + SCHEDULE_TOKEN).run(application -> {
            var properties = application.getBean(JourneyPlannerProperties.class);

            assertThat(properties.grpcToken()).isEqualTo(PLANNER_TOKEN);
            assertThat(properties.schedule().token()).isEqualTo(SCHEDULE_TOKEN);
            assertThat(properties.toString()).contains("[REDACTED]").doesNotContain(PLANNER_TOKEN, SCHEDULE_TOKEN);
            assertThat(properties.schedule().toString()).contains("[REDACTED]").doesNotContain(SCHEDULE_TOKEN);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"journey-planner.maximum-trips=0", "journey-planner.maximum-stop-times=0",
            "journey-planner.refresh-interval=0s", "journey-planner.schedule.address=",
            "journey-planner.feeds[0].city-id=krakow,journey-planner.feeds[0].source-id=mpk-bus,"
                    + "journey-planner.feeds[1].city-id=krakow,journey-planner.feeds[1].source-id=mpk-bus"})
    void invalidSettingsStopTheStart(String settings) {
        context.withPropertyValues(settings.split(",")).run(application -> {
            assertThat(application).hasFailed();
            assertThat(application.getStartupFailure()).hasRootCauseInstanceOf(IllegalArgumentException.class);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r", "\t", " ", "\u007f", "\u017c"})
    void tokenWithACharacterThatIsNotVisibleAsciiIsRefused(String character) {
        for (String variable : List.of("JOURNEY_PLANNER_GRPC_TOKEN", "JOURNEY_PLANNER_SCHEDULE_TOKEN")) {
            new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer())
                    .withInitializer(started -> started.getEnvironment().getPropertySources().addFirst(
                            new MapPropertySource("token", Map.of(variable, "fake" + character + "token"))))
                    .withUserConfiguration(PropertiesOnly.class).run(application ->
                            assertThat(application.getStartupFailure()).rootCause()
                                    .hasMessage("Refused setting: " + variable));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.0.0.0", ""})
    void emptyTokenOutsideLoopbackStopsTheStart(String address) {
        var application = new SpringApplicationBuilder(JourneyPlannerApplication.class)
                .bannerMode(Banner.Mode.OFF).logStartupInfo(false);

        assertThatThrownBy(() -> application.run("--JOURNEY_PLANNER_GRPC_ADDRESS=" + address,
                "--JOURNEY_PLANNER_GRPC_PORT=0", "--JOURNEY_PLANNER_GRPC_TOKEN=",
                "--JOURNEY_PLANNER_SCHEDULE_TOKEN=" + SCHEDULE_TOKEN).close())
                .hasRootCauseInstanceOf(IllegalArgumentException.class)
                .rootCause().hasMessage("Refused setting: JOURNEY_PLANNER_GRPC_TOKEN");
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(JourneyPlannerProperties.class)
    static class PropertiesOnly {
    }
}
