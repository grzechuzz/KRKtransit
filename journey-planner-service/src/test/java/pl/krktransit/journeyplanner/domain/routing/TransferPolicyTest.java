package pl.krktransit.journeyplanner.domain.routing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TransferPolicyTest {
    private static final Instant ARRIVAL = Instant.parse("2027-01-12T08:00:00Z");

    @ParameterizedTest
    @CsvSource({"-1, false, false", "59, false, false", "60, true, true", "179, true, true", "180, true, false"})
    void slackDecidesWhetherATransferExistsAndWhetherItIsShort(long seconds, boolean possible, boolean isShort) {
        TransferPolicy policy = TransferPolicy.STANDARD;

        Duration slack = policy.slack(ARRIVAL, ARRIVAL.plusSeconds(seconds));

        assertThat(slack).isEqualTo(Duration.ofSeconds(seconds));
        assertThat(policy.allows(slack)).isEqualTo(possible);
        assertThat(policy.isShort(slack)).isEqualTo(isShort);
    }
}
