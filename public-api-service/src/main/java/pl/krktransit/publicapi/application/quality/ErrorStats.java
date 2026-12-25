package pl.krktransit.publicapi.application.quality;

import java.util.ArrayList;
import java.util.List;

final class ErrorStats {
    private static final double PERCENTILE = 0.95;
    private final List<Long> absolute = new ArrayList<>();
    private long sum;

    void add(long errorSeconds) {
        sum += errorSeconds;
        absolute.add(Math.abs(errorSeconds));
    }

    ErrorSummary summary() {
        var sorted = absolute.stream().sorted().toList();
        long sumAbsolute = sorted.stream().mapToLong(Long::longValue).sum();
        return new ErrorSummary(sorted.size(), sum, sumAbsolute, percentile(sorted));
    }

    private static long percentile(List<Long> sorted) {
        int rank = (int) Math.ceil(PERCENTILE * sorted.size());
        return sorted.get(Math.max(rank, 1) - 1);
    }
}
