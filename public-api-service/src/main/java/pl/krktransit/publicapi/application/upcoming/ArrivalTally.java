package pl.krktransit.publicapi.application.upcoming;

import java.util.concurrent.atomic.AtomicLong;

public final class ArrivalTally {
    private final AtomicLong model = new AtomicLong();
    private final AtomicLong modelMissing = new AtomicLong();
    private final AtomicLong operator = new AtomicLong();
    private final AtomicLong operatorMissing = new AtomicLong();

    void modelRow(UpcomingStop row) { counterFor(row, model, modelMissing).incrementAndGet(); }

    void operatorRow(UpcomingStop row) { counterFor(row, operator, operatorMissing).incrementAndGet(); }

    private static AtomicLong counterFor(UpcomingStop row, AtomicLong predicted, AtomicLong missing) {
        return hasPrediction(row) ? predicted : missing;
    }

    private static boolean hasPrediction(UpcomingStop row) { return row.predictionSource() != null; }

    public Counts drain() {
        return new Counts(model.getAndSet(0), modelMissing.getAndSet(0), operator.getAndSet(0),
                operatorMissing.getAndSet(0));
    }

    public record Counts(long model, long modelMissing, long operator, long operatorMissing) {}
}
