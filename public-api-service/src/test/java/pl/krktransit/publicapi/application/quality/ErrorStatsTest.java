package pl.krktransit.publicapi.application.quality;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class ErrorStatsTest {
    @Test
    void summarisesSignedSumAbsoluteSumAndNearestRankPercentile() {
        var stats = new ErrorStats();
        LongStream.rangeClosed(1, 20).forEach(value -> stats.add(value % 2 == 0 ? value : -value));

        assertThat(stats.summary()).isEqualTo(new ErrorSummary(20, 10, 210, 19));
    }

    @Test
    void aSingleErrorIsItsOwnPercentile() {
        var stats = new ErrorStats();
        stats.add(-42);

        assertThat(stats.summary()).isEqualTo(new ErrorSummary(1, -42, 42, 42));
    }
}
