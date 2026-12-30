package pl.krktransit.journeyplanner.support;

import static pl.krktransit.journeyplanner.support.SyntheticTimetable.seconds;

import com.google.protobuf.Timestamp;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.health.v1.HealthCheckRequest;
import io.grpc.health.v1.HealthCheckResponse.ServingStatus;
import io.grpc.health.v1.HealthGrpc;
import io.grpc.stub.AbstractStub;
import io.grpc.stub.MetadataUtils;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import org.springframework.beans.factory.config.DestructionAwareBeanPostProcessor;
import org.springframework.boot.Banner;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.grpc.server.lifecycle.GrpcServerLifecycle;
import org.springframework.grpc.server.lifecycle.GrpcServerTerminatedEvent;
import pl.krktransit.journeyplanner.adapter.outbound.raptor.RaptorJourneyRouter;
import pl.krktransit.journeyplanner.application.port.JourneyRouter;
import pl.krktransit.journeyplanner.bootstrap.JourneyPlannerApplication;
import pl.krktransit.journeyplanner.contracts.v1.Endpoint;
import pl.krktransit.journeyplanner.contracts.v1.JourneyPlannerServiceGrpc;
import pl.krktransit.journeyplanner.contracts.v1.SearchJourneysRequest;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;

public final class RunningPlanner implements AutoCloseable {
    public static final String TOKEN = "planner-secret-token";
    public static final String SCHEDULE_TOKEN = "schedule-secret-token";
    public static final String GRPC_STOPPED = "grpcServerStopped";

    public final FakeScheduleService schedule = new FakeScheduleService();
    public final MutableClock clock = new MutableClock(at("12:00"));
    public final List<String> endings = new CopyOnWriteArrayList<>();
    private final JourneyRouter router;
    private final List<ManagedChannel> channels = new ArrayList<>();
    private ConfigurableApplicationContext context;

    public RunningPlanner() {
        this(UnaryOperator.identity());
    }

    public RunningPlanner(UnaryOperator<JourneyRouter> around) {
        router = around.apply(new RaptorJourneyRouter());
        schedule.requireToken(SCHEDULE_TOKEN);
    }

    public static Instant at(String time) {
        return new ServiceDay(SyntheticTimetable.DAY).at(seconds(time));
    }

    public RunningPlanner start() {
        return start("--JOURNEY_PLANNER_GRPC_TOKEN=" + TOKEN, "--JOURNEY_PLANNER_SCHEDULE_TOKEN=" + SCHEDULE_TOKEN);
    }

    public RunningPlanner start(String... settings) {
        List<String> arguments = new ArrayList<>(Arrays.asList(settings));
        arguments.add("--JOURNEY_PLANNER_GRPC_PORT=0");
        arguments.add("--JOURNEY_PLANNER_SCHEDULE_ADDRESS=static://127.0.0.1:" + schedule.listen());
        arguments.add("--journey-planner.refresh-interval=100ms");
        context = new SpringApplicationBuilder(JourneyPlannerApplication.class).bannerMode(Banner.Mode.OFF)
                .initializers(started -> replaceBeans((GenericApplicationContext) started))
                .run(arguments.toArray(String[]::new));
        return this;
    }

    public JourneyPlannerServiceGrpc.JourneyPlannerServiceBlockingStub client(String token) {
        return authorized(JourneyPlannerServiceGrpc.newBlockingStub(channel()), token);
    }

    public JourneyPlannerServiceGrpc.JourneyPlannerServiceFutureStub futureClient() {
        return authorized(JourneyPlannerServiceGrpc.newFutureStub(channel()), TOKEN);
    }

    public ServingStatus health(String token, String service) {
        return authorized(HealthGrpc.newBlockingStub(channel()), token)
                .check(HealthCheckRequest.newBuilder().setService(service).build()).getStatus();
    }

    public static SearchJourneysRequest request(String origin, String destination, Instant time) {
        return SearchJourneysRequest.newBuilder().setOrigin(Endpoint.newBuilder().setStopCode(origin))
                .setDestination(Endpoint.newBuilder().setStopCode(destination))
                .setTime(Timestamp.newBuilder().setSeconds(time.getEpochSecond())).build();
    }

    public ConfigurableApplicationContext context() {
        return context;
    }

    @Override
    public void close() {
        channels.forEach(ManagedChannel::shutdownNow);
        if (context != null) {
            context.close();
        }
        schedule.close();
    }

    private synchronized ManagedChannel channel() {
        if (channels.isEmpty()) {
            int port = context.getBean(GrpcServerLifecycle.class).getPort();
            channels.add(ManagedChannelBuilder.forAddress("127.0.0.1", port).usePlaintext().build());
        }
        return channels.getFirst();
    }

    private static <T extends AbstractStub<T>> T authorized(T stub, String token) {
        Metadata headers = new Metadata();
        if (!token.isEmpty()) {
            headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + token);
        }
        return stub.withDeadlineAfter(20, TimeUnit.SECONDS)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    }

    private void replaceBeans(GenericApplicationContext started) {
        started.registerBean("testClock", Clock.class, () -> clock, bean -> bean.setPrimary(true));
        started.registerBean("testRouter", JourneyRouter.class, () -> router, bean -> bean.setPrimary(true));
        started.addApplicationListener(event -> {
            if (event instanceof GrpcServerTerminatedEvent) {
                endings.add(GRPC_STOPPED);
            }
        });
        started.getBeanFactory().addBeanPostProcessor(new DestructionAwareBeanPostProcessor() {
            @Override
            public void postProcessBeforeDestruction(Object bean, String name) {
                endings.add(name);
            }
        });
    }
}
