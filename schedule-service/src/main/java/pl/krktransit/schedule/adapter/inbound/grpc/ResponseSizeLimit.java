package pl.krktransit.schedule.adapter.inbound.grpc;

import com.google.protobuf.MessageLite;
import io.grpc.StatusRuntimeException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.krktransit.schedule.application.querying.ResponseBudget;
import pl.krktransit.schedule.application.querying.ResponseTooLarge;

final class ResponseSizeLimit {
    private static final Logger LOG = LoggerFactory.getLogger(ResponseSizeLimit.class);
    private final GrpcFailureMapper failures;

    ResponseSizeLimit(GrpcFailureMapper failures) {
        this.failures = failures;
    }

    <T extends MessageLite> T enforce(Supplier<String> request, Supplier<T> action) {
        T response;
        try {
            response = action.get();
        } catch (ResponseTooLarge failure) {
            throw refusal(request.get(), "minimum_size_bytes", failure.minimumBytes());
        }
        int size = response.getSerializedSize();
        if (size > ResponseBudget.MAX_BYTES) throw refusal(request.get(), "size_bytes", size);
        return response;
    }

    private StatusRuntimeException refusal(String request, String measure, long bytes) {
        LOG.warn("Schedule response refused: {} {}={} limit_bytes={}",
                request, measure, bytes, ResponseBudget.MAX_BYTES);
        return failures.responseTooLarge();
    }
}
