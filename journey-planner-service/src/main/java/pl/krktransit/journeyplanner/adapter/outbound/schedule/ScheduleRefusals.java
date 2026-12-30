package pl.krktransit.journeyplanner.adapter.outbound.schedule;

import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import pl.krktransit.journeyplanner.application.port.SourceFailure;

final class ScheduleRefusals {
    private static final Metadata.Key<String> ERROR_CODE =
            Metadata.Key.of("schedule-error-code", Metadata.ASCII_STRING_MARSHALLER);
    private static final Pattern CODE = Pattern.compile("[A-Z_]{1,64}");
    private static final String INVALID_REPLY = "INVALID_RESPONSE";

    SourceFailure translate(StatusRuntimeException refusal,
                            BiFunction<SourceFailure.Kind, String, SourceFailure> failure) {
        Status.Code status = refusal.getStatus().getCode();
        Optional<String> code = code(refusal);
        return failure.apply(kind(status, code), code.orElse(status.name()));
    }

    SourceFailure invalidReply(BiFunction<SourceFailure.Kind, String, SourceFailure> failure) {
        return failure.apply(SourceFailure.Kind.CONFIGURATION, INVALID_REPLY);
    }

    private static Optional<String> code(StatusRuntimeException refusal) {
        return Optional.ofNullable(refusal.getTrailers()).map(trailers -> trailers.get(ERROR_CODE))
                .filter(value -> CODE.matcher(value).matches());
    }

    private static SourceFailure.Kind kind(Status.Code status, Optional<String> code) {
        return switch (code.orElse("")) {
            case "CONCURRENCY_LIMIT_REACHED" -> SourceFailure.Kind.TEMPORARY;
            case "VERSION_UNAVAILABLE", "PROJECTION_NOT_READY" -> SourceFailure.Kind.VERSION_GONE;
            case "RESPONSE_TOO_LARGE" -> SourceFailure.Kind.RESPONSE_TOO_LARGE;
            case "CALENDAR_UNAVAILABLE" -> SourceFailure.Kind.NO_CALENDAR;
            default -> kindOfStatus(status, code.isPresent());
        };
    }

    private static SourceFailure.Kind kindOfStatus(Status.Code status, boolean coded) {
        return switch (status) {
            case UNAVAILABLE, DEADLINE_EXCEEDED, INTERNAL, UNKNOWN, ABORTED, CANCELLED -> SourceFailure.Kind.TEMPORARY;
            case RESOURCE_EXHAUSTED -> coded ? SourceFailure.Kind.TEMPORARY : SourceFailure.Kind.RESPONSE_TOO_LARGE;
            default -> SourceFailure.Kind.CONFIGURATION;
        };
    }
}
