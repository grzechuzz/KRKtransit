package pl.krktransit.publicapi.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import pl.krktransit.publicapi.application.quality.Coverage;
import pl.krktransit.publicapi.application.quality.ErrorKey;
import pl.krktransit.publicapi.application.quality.ErrorSummary;
import pl.krktransit.publicapi.application.quality.ForecastSource;
import pl.krktransit.publicapi.application.quality.QualityCounts;
import pl.krktransit.publicapi.application.quality.QualitySnapshot;
import pl.krktransit.publicapi.application.quality.SampleScope;

class QualityLinesTest {
    private static final SampleScope FIRST = new SampleScope("lightgbm-e2", "139", 1);

    @Test
    void formatsErrorsCoverageAndHealthAsLogfmtSummaries() {
        var snapshot = new QualitySnapshot(
                Map.of(new ErrorKey(ForecastSource.ZTP, FIRST), new ErrorSummary(4, 40, 80, 30),
                        new ErrorKey(ForecastSource.ML, FIRST), new ErrorSummary(4, -8, 48, 20)),
                Map.of(FIRST, new Coverage(5, 5, 4, 4)), new QualityCounts(5, 4, 1, 2, 1, 3, 0, 6, 12));

        assertThat(QualityLines.format(snapshot)).containsExactly(
                "event=prediction_quality source=ml model=lightgbm-e2 line=139 ahead=1 n=4 sum_s=-8 sum_abs_s=48 p95_abs_s=20",
                "event=prediction_quality source=ztp model=lightgbm-e2 line=139 ahead=1 n=4 sum_s=40 sum_abs_s=80 p95_abs_s=30",
                "event=prediction_coverage model=lightgbm-e2 line=139 ahead=1 sampled=5 ml=5 ztp=4 both=4",
                "event=prediction_quality_health sampled_5m=5 resolved_5m=4 estimated_5m=1 late_event_5m=2 unpaired_5m=1"
                        + " expired_5m=3 dropped_5m=0 skipped_5m=6 pending=12");
    }

    @Test
    void replacesCharactersThatWouldBreakTheLineFormat() {
        var scope = new SampleScope("model v2=x", "139", 2);
        var snapshot = new QualitySnapshot(Map.of(), Map.of(scope, new Coverage(1, 0, 1, 0)),
                new QualityCounts(1, 0, 0, 0, 1, 0, 0, 0, 0));

        assertThat(QualityLines.format(snapshot).getFirst())
                .isEqualTo("event=prediction_coverage model=model_v2_x line=139 ahead=2 sampled=1 ml=0 ztp=1 both=0");
    }
}
