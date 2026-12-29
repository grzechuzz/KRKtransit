package pl.krktransit.schedule.application.querying;

public final class ResponseTooLarge extends RuntimeException {
    private final long minimumBytes;

    public ResponseTooLarge(long minimumBytes) {
        super("Response needs at least " + minimumBytes + " bytes, limit is " + ResponseBudget.MAX_BYTES);
        this.minimumBytes = minimumBytes;
    }

    public long minimumBytes() { return minimumBytes; }
}
