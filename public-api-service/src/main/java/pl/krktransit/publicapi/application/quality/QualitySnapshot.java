package pl.krktransit.publicapi.application.quality;

import java.util.Map;

public record QualitySnapshot(Map<ErrorKey, ErrorSummary> errors, Map<SampleScope, Coverage> coverage, QualityCounts counts) {
    public QualitySnapshot {
        errors = Map.copyOf(errors);
        coverage = Map.copyOf(coverage);
    }
}
