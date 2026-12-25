package pl.krktransit.livevehicles.bootstrap;

import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.server.GlobalServerInterceptor;
import pl.krktransit.livevehicles.adapter.inbound.grpc.BearerTokenInterceptor;
import pl.krktransit.livevehicles.adapter.inbound.grpc.LiveVehiclesGrpcEndpoint;
import pl.krktransit.livevehicles.adapter.inbound.stream.ProjectionLoop;
import pl.krktransit.livevehicles.adapter.inbound.stream.StreamConsumer;
import pl.krktransit.livevehicles.adapter.outbound.memory.InMemoryTripForecasts;
import pl.krktransit.livevehicles.adapter.outbound.memory.InMemoryVehiclePositions;
import pl.krktransit.livevehicles.application.LiveVehicleQueries;
import pl.krktransit.livevehicles.application.ObservationSource;
import pl.krktransit.livevehicles.application.ProjectionHealth;
import pl.krktransit.livevehicles.application.TripForecasts;
import pl.krktransit.livevehicles.application.VehiclePositions;

@Configuration(proxyBeanMethods = false)
class LiveVehiclesConfiguration {
    @Bean
    Clock liveVehiclesClock() { return Clock.systemUTC(); }

    @Bean
    VehiclePositions vehiclePositions(LiveVehiclesProperties properties) {
        return new InMemoryVehiclePositions(properties.retention(), properties.maximumVehicles());
    }

    @Bean
    TripForecasts tripForecasts(LiveVehiclesProperties properties) {
        return new InMemoryTripForecasts(properties.forecastRetention(), properties.maximumForecasts());
    }

    @Bean(destroyMethod = "close")
    RedisConnections redisConnections(LiveVehiclesProperties properties) { return new RedisConnections(properties.redis()); }

    @Bean(destroyMethod = "close")
    StreamConsumer liveObservations(RedisConnections connections, LiveVehiclesProperties properties) {
        return new StreamConsumer(connections::open, properties.streamPrefix(), properties.sourceIds(),
                properties.readCount(), properties.readBlock());
    }

    @Bean
    LiveVehicleQueries liveVehicleQueries(VehiclePositions positions, TripForecasts forecasts, Clock clock) {
        return new LiveVehicleQueries(positions, forecasts, clock);
    }

    @Bean
    LiveVehiclesGrpcEndpoint liveVehiclesGrpcEndpoint(LiveVehicleQueries queries) { return new LiveVehiclesGrpcEndpoint(queries); }

    @Bean
    @GlobalServerInterceptor
    BearerTokenInterceptor liveVehiclesAuthentication(LiveVehiclesProperties properties,
            @Value("${spring.grpc.server.address:127.0.0.1}") InetAddress address) {
        requireTokenOnExternalBind(address, properties.grpcToken());
        return new BearerTokenInterceptor(properties.grpcToken());
    }

    private void requireTokenOnExternalBind(InetAddress address, String token) {
        if (missingExternalToken(address, token)) {
            throw new IllegalArgumentException("LIVE_VEHICLES_GRPC_TOKEN is required when binding beyond loopback");
        }
    }

    private boolean missingExternalToken(InetAddress address, String token) {
        return !address.isLoopbackAddress() && token.isBlank();
    }

    @Bean(destroyMethod = "close")
    ProjectionLoop projectionLoop(ObservationSource source, VehiclePositions positions, TripForecasts forecasts,
                                  LiveVehiclesProperties properties, Clock clock, ProjectionHealth health) {
        return new ProjectionLoop(source, positions, forecasts, properties.sourceIds(), properties.replayWindow(),
                properties.retryDelay(), properties.shutdownTimeout(), clock, health);
    }

    @Bean
    ProjectionHealth projectionHealth(LiveVehiclesProperties properties, Clock clock) {
        return new ProjectionHealth(properties.sourceIds(), clock.instant());
    }

    @Bean(destroyMethod = "close")
    HealthReports healthReports(ProjectionHealth health, VehiclePositions positions, Clock clock) {
        return new HealthReports(new HealthReport(health, positions, clock)::lines, Duration.ofMinutes(1));
    }

    @Bean
    @ConditionalOnProperty(name = "live-vehicles.jobs-enabled", havingValue = "true", matchIfMissing = true)
    ProjectionJobs projectionJobs(ProjectionLoop loop, ConfigurableApplicationContext context) {
        return new ProjectionJobs(loop, context);
    }
}
