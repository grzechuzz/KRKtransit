package pl.krktransit.publicapi.bootstrap;

import io.grpc.ManagedChannel;
import java.time.Clock;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.GrpcChannelFactory;
import pl.krktransit.publicapi.adapter.outbound.grpc.CachedScheduleSource;
import pl.krktransit.publicapi.adapter.outbound.grpc.GrpcArrivalEventSource;
import pl.krktransit.publicapi.adapter.outbound.grpc.GrpcCallSettings;
import pl.krktransit.publicapi.adapter.outbound.grpc.GrpcOperatorForecastSource;
import pl.krktransit.publicapi.adapter.outbound.grpc.GrpcPredictionSource;
import pl.krktransit.publicapi.adapter.outbound.grpc.GrpcScheduleSource;
import pl.krktransit.publicapi.adapter.outbound.grpc.GrpcStatisticsSource;
import pl.krktransit.publicapi.adapter.outbound.grpc.GrpcVehiclePositionsSource;
import pl.krktransit.publicapi.application.delaymap.LineDelayMap;
import pl.krktransit.publicapi.application.quality.ArrivalEventSource;
import pl.krktransit.publicapi.application.quality.QualitySampler;
import pl.krktransit.publicapi.application.quality.QualitySettings;
import pl.krktransit.publicapi.application.upcoming.ArrivalTally;
import pl.krktransit.publicapi.application.schedule.ScheduleLookups;
import pl.krktransit.publicapi.application.schedule.ScheduleSource;
import pl.krktransit.publicapi.application.statistics.LineStatistics;
import pl.krktransit.publicapi.application.statistics.StatisticsSource;
import pl.krktransit.publicapi.application.upcoming.OperatorForecastSource;
import pl.krktransit.publicapi.application.upcoming.PredictionSource;
import pl.krktransit.publicapi.application.upcoming.UpcomingStops;
import pl.krktransit.publicapi.application.vehicles.LiveVehicles;
import pl.krktransit.publicapi.application.vehicles.PositionSnapshot;
import pl.krktransit.publicapi.application.vehicles.VehiclePositionsSource;

@Configuration(proxyBeanMethods = false)
class PublicApiConfiguration {
    @Bean
    Clock publicApiClock() { return Clock.systemUTC(); }

    @Bean(destroyMethod = "shutdown")
    ManagedChannel statisticsChannel(GrpcChannelFactory channels, PublicApiProperties properties) {
        return channels.createChannel(properties.statistics().address());
    }

    @Bean(destroyMethod = "shutdown")
    ManagedChannel scheduleChannel(GrpcChannelFactory channels, PublicApiProperties properties) {
        return channels.createChannel(properties.schedule().address());
    }

    @Bean(destroyMethod = "shutdown")
    ManagedChannel liveVehiclesChannel(GrpcChannelFactory channels, PublicApiProperties properties) {
        return channels.createChannel(properties.liveVehicles().address());
    }

    @Bean
    StatisticsSource statisticsSource(ManagedChannel statisticsChannel, PublicApiProperties properties) {
        return new GrpcStatisticsSource(statisticsChannel, properties.statistics().calls());
    }

    @Bean
    ScheduleSource scheduleSource(ManagedChannel scheduleChannel, PublicApiProperties properties, Clock clock) {
        var settings = properties.schedule();
        var client = new GrpcScheduleSource(scheduleChannel, settings.calls(), settings.maximumConcurrentLookups());
        return new CachedScheduleSource(client, settings.tripCacheSize(), settings.tripStopsCacheSize(),
                settings.hashRefresh(), settings.lineRoutesCacheSize(), settings.lineRoutesCacheTtl(), clock);
    }

    @Bean
    VehiclePositionsSource vehiclePositionsSource(ManagedChannel liveVehiclesChannel, PublicApiProperties properties) {
        return new GrpcVehiclePositionsSource(liveVehiclesChannel, properties.liveVehicles().calls());
    }

    @Bean
    PredictionSource predictionSource(GrpcChannelFactory channels, PublicApiProperties properties) {
        var settings = properties.prediction();
        if (!settings.enabled()) return PredictionSource.DISABLED;
        return new GrpcPredictionSource(channels.createChannel(settings.address()), settings.calls());
    }

    @Bean
    OperatorForecastSource operatorForecastSource(ManagedChannel liveVehiclesChannel, PublicApiProperties properties) {
        return new GrpcOperatorForecastSource(liveVehiclesChannel, properties.liveVehicles().calls());
    }

    @Bean
    LineStatistics lineStatistics(StatisticsSource statistics) { return new LineStatistics(statistics); }

    @Bean
    LineDelayMap lineDelayMap(ScheduleSource schedule, StatisticsSource statistics) {
        return new LineDelayMap(schedule, statistics);
    }

    @Bean
    ScheduleLookups scheduleLookups(ScheduleSource schedule) { return new ScheduleLookups(schedule); }

    @Bean
    PositionSnapshot positionSnapshot(VehiclePositionsSource positions, PublicApiProperties properties, Clock clock) {
        return new PositionSnapshot(positions, properties.liveVehicles().snapshotLifetime(), clock);
    }

    @Bean
    LiveVehicles liveVehicles(PositionSnapshot positions, ScheduleSource schedule) {
        return new LiveVehicles(positions, schedule);
    }

    @Bean
    UpcomingStops upcomingStops(PositionSnapshot positions, ScheduleLookups schedule, PredictionSource predictions,
                                OperatorForecastSource forecasts, PublicApiProperties properties,
                                ArrivalTally tally) {
        return new UpcomingStops(positions, schedule, predictions, forecasts, properties.prediction().lines(), tally);
    }

    @Bean
    ArrivalTally arrivalTally() { return new ArrivalTally(); }

    @Bean
    ArrivalEventSource arrivalEventSource(ManagedChannel statisticsChannel, PublicApiProperties properties) {
        var statistics = properties.statistics();
        return new GrpcArrivalEventSource(statisticsChannel,
                new GrpcCallSettings(statistics.token(), properties.quality().eventsDeadline()));
    }

    @Bean
    QualitySampler qualitySampler(LiveVehicles vehicles, PositionSnapshot positions, ScheduleLookups schedule,
                                  PredictionSource predictions, OperatorForecastSource forecasts, ArrivalEventSource arrivals,
                                  PublicApiProperties properties, Clock clock) {
        var quality = properties.quality();
        var settings = new QualitySettings(quality.cityId(), properties.prediction().lines(), quality.maximumTripsPerCycle(),
                quality.maximumPending(), quality.maximumAge(), quality.lookback(), quality.maximumCycle());
        return new QualitySampler(vehicles, positions, schedule, predictions, forecasts, arrivals, settings, clock);
    }

    @Bean(destroyMethod = "close")
    QualityReports qualityReports(QualitySampler sampler, PublicApiProperties properties) {
        var quality = properties.quality();
        return new QualityReports(sampler, quality.enabled(), quality.interval());
    }

    @Bean(destroyMethod = "close")
    HealthReports healthReports(ArrivalTally tally) {
        return new HealthReports(() -> ArrivalsHealthLine.format(tally.drain()), Duration.ofMinutes(1));
    }
}
