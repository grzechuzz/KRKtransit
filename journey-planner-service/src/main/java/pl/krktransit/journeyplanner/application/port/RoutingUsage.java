package pl.krktransit.journeyplanner.application.port;

public record RoutingUsage(int days, int limit) {
    public RoutingUsage {
        if (days < 0 || days > limit) {
            throw new IllegalArgumentException("routing usage must stay between zero and its limit");
        }
    }
}
