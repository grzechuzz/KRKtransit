package pl.krktransit.schedule.adapter.inbound.grpc;

import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public final class ConcurrentCallsInterceptor implements ServerInterceptor {
    private final Semaphore permits;
    private final Predicate<MethodDescriptor<?, ?>> limited;

    public ConcurrentCallsInterceptor(int maximum) {
        this(maximum, method -> true);
    }

    private ConcurrentCallsInterceptor(int maximum, Predicate<MethodDescriptor<?, ?>> limited) {
        if (maximum < 1) throw new IllegalArgumentException("Maximum concurrent gRPC calls must be positive");
        permits = new Semaphore(maximum);
        this.limited = limited;
    }

    public static ConcurrentCallsInterceptor forMethods(int maximum, List<MethodDescriptor<?, ?>> methods) {
        var names = methods.stream().map(MethodDescriptor::getFullMethodName).collect(Collectors.toUnmodifiableSet());
        return new ConcurrentCallsInterceptor(maximum, method -> names.contains(method.getFullMethodName()));
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call,
            Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        if (!limited.test(call.getMethodDescriptor())) return next.startCall(call, headers);
        if (!permits.tryAcquire()) {
            refuse(call);
            return new ServerCall.Listener<>() {};
        }

        var released = new AtomicBoolean();
        Runnable release = () -> {
            if (released.compareAndSet(false, true)) permits.release();
        };
        try {
            var listener = next.startCall(call, headers);
            return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(listener) {
                @Override
                public void onMessage(ReqT message) { invoke(() -> super.onMessage(message)); }

                @Override
                public void onHalfClose() { invoke(super::onHalfClose); }

                @Override
                public void onReady() { invoke(super::onReady); }

                @Override
                public void onCancel() {
                    try { super.onCancel(); } finally { release.run(); }
                }

                @Override
                public void onComplete() {
                    try { super.onComplete(); } finally { release.run(); }
                }

                private void invoke(Runnable callback) {
                    try { callback.run(); } catch (RuntimeException | Error failure) {
                        release.run();
                        throw failure;
                    }
                }
            };
        } catch (RuntimeException | Error failure) {
            release.run();
            throw failure;
        }
    }

    private static void refuse(ServerCall<?, ?> call) {
        var trailers = new Metadata();
        trailers.put(GrpcFailureMapper.ERROR_CODE, "CONCURRENCY_LIMIT_REACHED");
        call.close(Status.RESOURCE_EXHAUSTED.withDescription("Maximum concurrent schedule RPCs reached"), trailers);
    }
}
