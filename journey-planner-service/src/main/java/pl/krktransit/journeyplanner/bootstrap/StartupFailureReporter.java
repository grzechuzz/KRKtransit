package pl.krktransit.journeyplanner.bootstrap;

import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringBootExceptionReporter;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

@Order(Ordered.HIGHEST_PRECEDENCE)
final class StartupFailureReporter implements SpringBootExceptionReporter {
    private static final Logger LOG = LoggerFactory.getLogger(StartupFailureReporter.class);
    private static final Set<String> SOCKET_FAILURES =
            Set.of("java.net.BindException", "io.netty.channel.unix.Errors$NativeIoException");

    @Override
    public boolean reportException(Throwable failure) {
        LOG.error("Application start failed: {}", FailureSiteConverter.causes(failure)
                .map(cause -> FailureSiteConverter.site(cause) + safeDetail(cause))
                .collect(Collectors.joining(" cause: ")));
        return true;
    }

    private static String safeDetail(Throwable cause) {
        if (cause instanceof BindException binding) {
            return " property=" + binding.getName();
        }
        if (cause instanceof RefusedSetting refused) {
            return " setting=" + refused.setting();
        }
        return SOCKET_FAILURES.contains(cause.getClass().getName()) ? " reason=" + cause.getMessage() : "";
    }
}
