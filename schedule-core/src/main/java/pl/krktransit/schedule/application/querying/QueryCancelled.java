package pl.krktransit.schedule.application.querying;

public final class QueryCancelled extends RuntimeException {
    public QueryCancelled() { super("Schedule query cancelled"); }
}
