package pl.krktransit.journeyplanner.application.search;

import java.util.Objects;

public final class SearchRejected extends RuntimeException {
    public enum Reason { UNKNOWN_STOP, SAME_ORIGIN_AND_DESTINATION }

    private final Reason reason;

    public SearchRejected(Reason reason) {
        super("search rejected: " + Objects.requireNonNull(reason, "reason"));
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
