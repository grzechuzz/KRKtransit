package pl.krktransit.journeyplanner.bootstrap;

import ch.qos.logback.classic.pattern.ThrowableHandlingConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import pl.krktransit.journeyplanner.application.timetable.FailureSite;

public final class FailureSiteConverter extends ThrowableHandlingConverter {
    private static final int LONGEST_CHAIN = 10;

    @Override
    public String convert(ILoggingEvent event) {
        return event.getThrowableProxy() instanceof ThrowableProxy proxy ? describe(proxy.getThrowable()) : "";
    }

    static Stream<Throwable> causes(Throwable failure) {
        return Stream.iterate(failure, Objects::nonNull, Throwable::getCause).limit(LONGEST_CHAIN);
    }

    static String site(Throwable failure) {
        FailureSite site = FailureSite.of(failure);
        return "exception=" + site.type() + " at=" + site.place();
    }

    private static String describe(Throwable failure) {
        return causes(failure).map(FailureSiteConverter::site)
                .collect(Collectors.joining(" cause: ", "", System.lineSeparator()));
    }
}
