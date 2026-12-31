package pl.krktransit.journeyplanner.bootstrap;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import pl.krktransit.journeyplanner.application.timetable.FailureSite;

@SpringBootApplication
@EnableConfigurationProperties(JourneyPlannerProperties.class)
public class JourneyPlannerApplication {
    private static final System.Logger LOG = System.getLogger(JourneyPlannerApplication.class.getName());

    public static void main(String[] args) {
        Thread.setDefaultUncaughtExceptionHandler(JourneyPlannerApplication::logUncaught);
        SpringApplication.run(JourneyPlannerApplication.class, args);
    }

    static void logUncaught(Thread thread, Throwable failure) {
        FailureSite site = FailureSite.of(failure);
        LOG.log(System.Logger.Level.ERROR, "Thread ended: thread=" + thread.getName() + " exception=" + site.type()
                + " at=" + site.place());
    }
}
