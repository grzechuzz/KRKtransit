package pl.krktransit.journeyplanner.support;

import io.grpc.NameResolver;
import io.grpc.NameResolverProvider;
import io.grpc.Status;
import java.net.URI;
import java.net.UnknownHostException;

public final class FailingNameResolver extends NameResolverProvider {
    public static final String ADDRESS = "unresolvable:///schedule";
    public static final String MESSAGE = "characteristic resolver message";

    @Override
    protected boolean isAvailable() {
        return true;
    }

    @Override
    protected int priority() {
        return 5;
    }

    @Override
    public String getDefaultScheme() {
        return "unresolvable";
    }

    @Override
    public NameResolver newNameResolver(URI target, NameResolver.Args settings) {
        return new Resolver();
    }

    private static final class Resolver extends NameResolver {
        @Override
        public String getServiceAuthority() {
            return "schedule";
        }

        @Override
        public void start(Listener2 listener) {
            listener.onError(Status.UNAVAILABLE.withDescription(MESSAGE).withCause(new UnknownHostException(MESSAGE)));
        }

        @Override
        public void shutdown() {
        }
    }
}
