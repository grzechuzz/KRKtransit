package pl.krktransit.journeyplanner.bootstrap;

import static io.grpc.health.v1.HealthCheckResponse.ServingStatus.NOT_SERVING;
import static io.grpc.health.v1.HealthCheckResponse.ServingStatus.SERVING;
import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.health.v1.HealthCheckRequest;
import io.grpc.health.v1.HealthCheckResponse;
import io.grpc.health.v1.HealthGrpc;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.protobuf.services.HealthStatusManager;
import io.grpc.stub.StreamObserver;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.application.timetable.Readiness;
import pl.krktransit.journeyplanner.contracts.v1.JourneyPlannerServiceGrpc;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class ReadinessDuringImportTest {
    private static final VersionId CURRENT = version(SyntheticTimetable.BUS, "current");
    private static final VersionId NEXT = version(SyntheticTimetable.BUS, "next");
    private static final Duration OFTEN = Duration.ofMillis(20);
    private static final Duration NEVER_AGAIN = Duration.ofHours(1);

    private final PlannerFixture planner = new PlannerFixture();
    private final HealthStatusManager health = new HealthStatusManager();
    private final BlockingQueue<HealthCheckResponse.ServingStatus> statuses = new LinkedBlockingQueue<>();
    private final AtomicBoolean clockBroken = new AtomicBoolean();
    private final BlockingQueue<Instant> brokenReadings = new LinkedBlockingQueue<>();
    private ServingStatus serving;
    private Server server;
    private ManagedChannel channel;

    @AfterEach
    void stop() {
        serving.close();
        channel.shutdownNow();
        server.shutdownNow();
        planner.close();
    }

    @Test
    void lastLoadedDayExpiresWhileAnImportIsStillRunning() throws Exception {
        watchStatusEvery(OFTEN);
        planner.publish(CURRENT, 0, 0);
        planner.refresh.runCycle();
        assertNext(SERVING);
        planner.publish(NEXT, 0, 13);
        var held = planner.schedule.hold(request -> request.hash().equals(NEXT.hash()));
        CompletableFuture<Void> importing = CompletableFuture.runAsync(planner.refresh::runCycle);
        assertThat(held.awaitArrival()).isTrue();

        planner.clock.advance(Duration.ofDays(1));

        assertNext(NOT_SERVING);
        assertThat(serving.latest().serving()).isFalse();
        assertThat(importing).isNotDone();
        held.release();
        importing.get(10, TimeUnit.SECONDS);
        assertNext(SERVING);
    }

    @Test
    void swapIsFollowedAtOnceWithoutWaitingForTheNextEvaluation() throws Exception {
        watchStatusEvery(NEVER_AGAIN);
        planner.publish(CURRENT, 0, 13);

        planner.refresh.runCycle();

        assertNext(SERVING);
        assertThat(serving.latest().ready(SyntheticTimetable.BUS)).isTrue();
    }

    @Test
    void failedEvaluationDoesNotStopTheNextOnes() throws Exception {
        watchStatusEvery(OFTEN);
        clockBroken.set(true);
        planner.publish(CURRENT, 0, 13);
        planner.refresh.runCycle();
        assertThat(brokenReadings.poll(10, TimeUnit.SECONDS)).isNotNull();
        assertThat(brokenReadings.poll(10, TimeUnit.SECONDS)).isNotNull();

        clockBroken.set(false);

        assertNext(SERVING);
    }

    private void watchStatusEvery(Duration interval) throws IOException, InterruptedException {
        serving = new ServingStatus(new Readiness(planner.current, breakableClock()), planner.current, health,
                JourneyPlannerServiceGrpc.SERVICE_NAME, interval);
        String name = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(name).addService(health.getHealthService()).build().start();
        channel = InProcessChannelBuilder.forName(name).build();
        HealthGrpc.newStub(channel).watch(
                HealthCheckRequest.newBuilder().setService(JourneyPlannerServiceGrpc.SERVICE_NAME).build(),
                intoStatuses());
        assertNext(NOT_SERVING);
        serving.start();
    }

    private void assertNext(HealthCheckResponse.ServingStatus expected) throws InterruptedException {
        assertThat(statuses.poll(10, TimeUnit.SECONDS)).isEqualTo(expected);
    }

    private StreamObserver<HealthCheckResponse> intoStatuses() {
        return new StreamObserver<>() {
            @Override
            public void onNext(HealthCheckResponse response) {
                statuses.add(response.getStatus());
            }

            @Override
            public void onError(Throwable failure) {
            }

            @Override
            public void onCompleted() {
            }
        };
    }

    private Clock breakableClock() {
        return new Clock() {
            @Override
            public ZoneId getZone() {
                return planner.clock.getZone();
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return planner.clock.withZone(zone);
            }

            @Override
            public Instant instant() {
                if (clockBroken.get()) {
                    brokenReadings.add(planner.clock.instant());
                    throw new IllegalStateException("clock refused");
                }
                return planner.clock.instant();
            }
        };
    }
}
