package pl.krktransit.journeyplanner.support;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

public final class MutableNanoTime implements LongSupplier {
    private final AtomicLong now = new AtomicLong(Long.MAX_VALUE - 1);

    public void advance(Duration duration) { now.addAndGet(duration.toNanos()); }
    @Override public long getAsLong() { return now.get(); }
}
