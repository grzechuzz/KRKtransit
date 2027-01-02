package pl.krktransit.journeyplanner.bootstrap;

import io.grpc.protobuf.services.HealthStatusManager;
import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import org.springframework.boot.grpc.server.autoconfigure.GrpcServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.grpc.server.GlobalServerInterceptor;
import pl.krktransit.journeyplanner.adapter.inbound.grpc.BearerTokenInterceptor;
import pl.krktransit.journeyplanner.adapter.inbound.grpc.JourneyPlannerGrpcEndpoint;
import pl.krktransit.journeyplanner.adapter.outbound.raptor.RaptorJourneyRouter;
import pl.krktransit.journeyplanner.application.port.JourneyRouter;
import pl.krktransit.journeyplanner.application.port.TimetableSource;
import pl.krktransit.journeyplanner.application.search.JourneySearch;
import pl.krktransit.journeyplanner.application.search.SearchPool;
import pl.krktransit.journeyplanner.application.timetable.CurrentTimetable;
import pl.krktransit.journeyplanner.application.timetable.Readiness;
import pl.krktransit.journeyplanner.application.timetable.RefreshHistory;
import pl.krktransit.journeyplanner.application.timetable.SnapshotBuilder;
import pl.krktransit.journeyplanner.application.timetable.TimetableRefresh;
import pl.krktransit.journeyplanner.application.timetable.WarmUp;
import pl.krktransit.journeyplanner.domain.routing.RoutingPolicy;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;

@Configuration(proxyBeanMethods = false)
class JourneyPlannerConfiguration {
    @Bean
    Clock journeyPlannerClock() {
        return Clock.systemUTC();
    }

    @Bean
    TransferPolicy transferPolicy() {
        return TransferPolicy.STANDARD;
    }

    @Bean
    CurrentTimetable currentTimetable() {
        return new CurrentTimetable();
    }

    @Bean
    RefreshHistory refreshHistory() {
        return new RefreshHistory();
    }

    @Bean
    JourneyRouter journeyRouter() {
        return new RaptorJourneyRouter();
    }

    @Bean
    TimetableRefresh timetableRefresh(JourneyPlannerProperties properties, TimetableSource source,
                                      JourneyRouter router, TransferPolicy transfers, CurrentTimetable current,
                                      RefreshHistory history, Clock clock) {
        return new TimetableRefresh(properties.feedIds(), source, properties.limits(),
                new SnapshotBuilder(router, transfers, clock),
                new WarmUp(RoutingPolicy.STANDARD, System::nanoTime)::run, current, history, clock);
    }

    @Bean(destroyMethod = "close")
    TimetableRefreshJobs timetableRefreshJobs(TimetableRefresh refresh, JourneyPlannerProperties properties) {
        return new TimetableRefreshJobs(refresh::runCycle, properties.refreshInterval());
    }

    @Bean(destroyMethod = "close")
    @DependsOn(ScheduleClientConfiguration.CHANNEL)
    SearchPool searchPool(JourneyPlannerProperties properties, CurrentTimetable current, TransferPolicy transfers,
                          Clock clock) {
        var search = new JourneySearch(properties.feedIds(), current, RoutingPolicy.STANDARD, transfers, clock);
        return new SearchPool(search::search, System::nanoTime);
    }

    @Bean
    JourneyPlannerGrpcEndpoint journeyPlannerGrpcEndpoint(SearchPool pool, TransferPolicy transfers) {
        return new JourneyPlannerGrpcEndpoint(pool, transfers);
    }

    @Bean
    @GlobalServerInterceptor
    BearerTokenInterceptor journeyPlannerAuthentication(JourneyPlannerProperties properties,
                                                        GrpcServerProperties server) {
        requireTokenOnExternalBind(server.getAddress(), properties.grpcToken());
        return new BearerTokenInterceptor(properties.grpcToken());
    }

    @Bean(destroyMethod = "close")
    ServingStatus servingStatus(CurrentTimetable current, Clock clock, HealthStatusManager health,
                                JourneyPlannerGrpcEndpoint endpoint) {
        String service = endpoint.bindService().getServiceDescriptor().getName();
        return new ServingStatus(new Readiness(current, clock), current, health, service, ServingStatus.INTERVAL);
    }

    @Bean(destroyMethod = "close")
    HealthReports healthReports(JourneyPlannerProperties properties, CurrentTimetable current, RefreshHistory history,
                                SearchPool pool, ServingStatus serving, Clock clock) {
        var report = new HealthReport(properties.feedIds(), current, history, pool::drainLoad, serving::latest,
                properties.limits(), clock);
        return new HealthReports(report::lines, Duration.ofMinutes(1));
    }

    private static void requireTokenOnExternalBind(InetAddress address, String token) {
        if (token.isBlank() && !isLoopback(address)) {
            throw new RefusedSetting(RefusedSetting.GRPC_TOKEN);
        }
    }

    private static boolean isLoopback(InetAddress address) {
        return address != null && address.isLoopbackAddress();
    }
}
