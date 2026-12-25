package pl.krktransit.publicapi.application.quality;

public final class ArrivalEventsUnavailable extends RuntimeException {
    public ArrivalEventsUnavailable(String message, Throwable cause) { super(message, cause); }
}
