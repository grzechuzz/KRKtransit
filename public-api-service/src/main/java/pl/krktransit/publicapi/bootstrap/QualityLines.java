package pl.krktransit.publicapi.bootstrap;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import pl.krktransit.publicapi.application.quality.Coverage;
import pl.krktransit.publicapi.application.quality.ErrorKey;
import pl.krktransit.publicapi.application.quality.ErrorSummary;
import pl.krktransit.publicapi.application.quality.QualityCounts;
import pl.krktransit.publicapi.application.quality.QualitySnapshot;
import pl.krktransit.publicapi.application.quality.SampleScope;

final class QualityLines {
    private static final Comparator<SampleScope> BY_SCOPE = Comparator.comparing(SampleScope::model)
            .thenComparing(SampleScope::line).thenComparingInt(SampleScope::ahead);
    private static final Comparator<ErrorKey> BY_KEY = Comparator.comparing(ErrorKey::source).thenComparing(ErrorKey::scope, BY_SCOPE);

    private QualityLines() {}

    static List<String> format(QualitySnapshot snapshot) {
        return Stream.of(errorLines(snapshot.errors()), coverageLines(snapshot.coverage()), List.of(healthLine(snapshot.counts())))
                .flatMap(List::stream).toList();
    }

    private static List<String> errorLines(Map<ErrorKey, ErrorSummary> errors) {
        return errors.entrySet().stream().sorted(Map.Entry.comparingByKey(BY_KEY))
                .map(entry -> errorLine(entry.getKey(), entry.getValue())).toList();
    }

    private static String errorLine(ErrorKey key, ErrorSummary summary) {
        return "event=prediction_quality source=" + key.source().name().toLowerCase(Locale.ROOT) + scope(key.scope())
                + " n=" + summary.count() + " sum_s=" + summary.sumSeconds() + " sum_abs_s=" + summary.sumAbsoluteSeconds()
                + " p95_abs_s=" + summary.p95AbsoluteSeconds();
    }

    private static List<String> coverageLines(Map<SampleScope, Coverage> coverage) {
        return coverage.entrySet().stream().sorted(Map.Entry.comparingByKey(BY_SCOPE))
                .map(entry -> coverageLine(entry.getKey(), entry.getValue())).toList();
    }

    private static String coverageLine(SampleScope scope, Coverage coverage) {
        return "event=prediction_coverage" + scope(scope) + " sampled=" + coverage.sampled() + " ml=" + coverage.model()
                + " ztp=" + coverage.operator() + " both=" + coverage.both();
    }

    private static String healthLine(QualityCounts counts) {
        return "event=prediction_quality_health sampled_5m=" + counts.sampled() + " resolved_5m=" + counts.resolved()
                + " estimated_5m=" + counts.estimated() + " late_event_5m=" + counts.lateEvent()
                + " unpaired_5m=" + counts.unpaired() + " expired_5m=" + counts.expired() + " dropped_5m=" + counts.dropped()
                + " skipped_5m=" + counts.skipped() + " pending=" + counts.pending();
    }

    private static String scope(SampleScope scope) {
        return " model=" + safe(scope.model()) + " line=" + safe(scope.line()) + " ahead=" + scope.ahead();
    }

    private static String safe(String value) { return value.replaceAll("[^A-Za-z0-9._-]", "_"); }
}
