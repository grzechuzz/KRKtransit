package pl.krktransit.journeyplanner.domain.routing;

import java.time.Duration;
import java.time.Instant;

public record TransferPolicy(Duration minimum, Duration comfortable) {
    public static final TransferPolicy STANDARD = new TransferPolicy(Duration.ofSeconds(60), Duration.ofSeconds(180));

    public TransferPolicy {
        if (minimum.isNegative() || comfortable.compareTo(minimum) < 0) {
            throw new IllegalArgumentException("transfer thresholds must be ordered and not negative");
        }
    }

    public Duration slack(Instant arrival, Instant departure) {
        return Duration.between(arrival, departure);
    }

    public boolean allows(Duration slack) {
        return slack.compareTo(minimum) >= 0;
    }

    public boolean isShort(Duration slack) {
        return allows(slack) && slack.compareTo(comfortable) < 0;
    }
}
