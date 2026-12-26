package pl.krktransit.publicapi.application.quality;

import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

final class QualityWindow {
    private Map<ErrorKey, ErrorStats> errors = new HashMap<>();
    private Map<SampleScope, Coverage> coverage = new HashMap<>();
    private long resolved;
    private long estimated;
    private long lateEvent;
    private long unpaired;
    private long expired;
    private long dropped;
    private long skipped;

    synchronized void covered(SampleScope scope, boolean hasModel, boolean hasOperator) {
        coverage.merge(scope, Coverage.EMPTY.plus(hasModel, hasOperator), QualityWindow::combined);
        if (!isPaired(hasModel, hasOperator)) unpaired++;
    }

    synchronized void resolved(PendingSamples.Resolution resolution, ObservedArrival arrival) {
        resolution.resolved().forEach(sample -> record(sample, arrival));
        resolved += resolution.resolved().size();
        lateEvent += resolution.late();
    }

    synchronized void expired(PendingSamples.Expiry expiry) {
        expired += expiry.expired();
        estimated += expiry.estimated();
    }

    synchronized void dropped() { dropped++; }

    synchronized void skipped(int trips) { skipped += trips; }

    synchronized QualitySnapshot drain(int pending) {
        var snapshot = new QualitySnapshot(summaries(), coverage, counts(pending));
        reset();
        return snapshot;
    }

    private void record(Sample sample, ObservedArrival arrival) {
        add(ForecastSource.ML, sample, sample.errorSeconds(sample.modelArrival(), arrival));
        add(ForecastSource.ZTP, sample, sample.errorSeconds(sample.operatorArrival(), arrival));
        add(ForecastSource.SCHEDULE, sample, sample.errorSeconds(sample.scheduledArrival(), arrival));
    }

    private void add(ForecastSource source, Sample sample, long errorSeconds) {
        errors.computeIfAbsent(new ErrorKey(source, sample.scope()), key -> new ErrorStats()).add(errorSeconds);
    }

    private Map<ErrorKey, ErrorSummary> summaries() {
        return errors.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().summary()));
    }

    private QualityCounts counts(int pending) {
        long sampled = coverage.values().stream().mapToLong(Coverage::sampled).sum();
        return new QualityCounts(sampled, resolved, estimated, lateEvent, unpaired, expired, dropped, skipped, pending);
    }

    private void reset() {
        errors = new HashMap<>();
        coverage = new HashMap<>();
        resolved = estimated = lateEvent = unpaired = expired = dropped = skipped = 0;
    }

    static boolean isPaired(boolean hasModel, boolean hasOperator) { return hasModel && hasOperator; }

    private static Coverage combined(Coverage first, Coverage second) {
        return new Coverage(first.sampled() + second.sampled(), first.model() + second.model(),
                first.operator() + second.operator(), first.both() + second.both());
    }
}
