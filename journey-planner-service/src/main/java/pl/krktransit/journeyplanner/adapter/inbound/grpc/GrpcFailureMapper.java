package pl.krktransit.journeyplanner.adapter.inbound.grpc;

import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import pl.krktransit.journeyplanner.application.search.SearchRejected;

final class GrpcFailureMapper {
    private static final Metadata.Key<String> ERROR_CODE =
            Metadata.Key.of("planner-error-code", Metadata.ASCII_STRING_MARSHALLER);

    StatusRuntimeException invalidRequest(InvalidRequest failure) {
        return error(Status.INVALID_ARGUMENT, "INVALID_REQUEST", failure.getMessage());
    }

    StatusRuntimeException refused(SearchRejected.Reason reason) {
        return switch (reason) {
            case UNKNOWN_STOP -> error(Status.NOT_FOUND, reason.name(), "The stop or stop group is not known");
            case SAME_ORIGIN_AND_DESTINATION -> error(Status.INVALID_ARGUMENT, reason.name(),
                    "Origin and destination share a stop");
        };
    }

    StatusRuntimeException plannerBusy() {
        return error(Status.RESOURCE_EXHAUSTED, "PLANNER_BUSY", "The planner accepts no more searches now");
    }

    StatusRuntimeException searchFailed() {
        return error(Status.INTERNAL, "SEARCH_FAILED", "The search failed");
    }

    private static StatusRuntimeException error(Status status, String code, String description) {
        var trailers = new Metadata();
        trailers.put(ERROR_CODE, code);
        return status.withDescription(description).asRuntimeException(trailers);
    }
}
