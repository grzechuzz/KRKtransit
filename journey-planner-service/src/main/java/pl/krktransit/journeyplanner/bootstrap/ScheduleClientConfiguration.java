package pl.krktransit.journeyplanner.bootstrap;

import io.grpc.ManagedChannel;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.GrpcChannelFactory;
import pl.krktransit.journeyplanner.adapter.outbound.schedule.GrpcTimetableSource;

@Configuration(proxyBeanMethods = false)
class ScheduleClientConfiguration {
    static final String CHANNEL = "scheduleChannel";

    @Bean(name = CHANNEL, destroyMethod = "shutdown")
    ManagedChannel scheduleChannel(GrpcChannelFactory channels, JourneyPlannerProperties properties) {
        try {
            return channels.createChannel(properties.schedule().address());
        } catch (IllegalArgumentException invalidAddress) {
            throw new RefusedSetting(RefusedSetting.SCHEDULE_ADDRESS);
        }
    }

    @Bean
    GrpcTimetableSource timetableSource(ManagedChannel scheduleChannel, JourneyPlannerProperties properties) {
        return new GrpcTimetableSource(scheduleChannel, properties.schedule().token());
    }
}
