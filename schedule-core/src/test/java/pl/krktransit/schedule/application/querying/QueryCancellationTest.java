package pl.krktransit.schedule.application.querying;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class QueryCancellationTest {
    private final QueryCancellation cancellation = new QueryCancellation();
    private final AtomicInteger calls = new AtomicInteger();

    @Test
    void runsEveryOpenCallbackOnceAndRefusesFurtherWork() {
        cancellation.onCancel(calls::incrementAndGet);
        cancellation.onCancel(() -> calls.addAndGet(10)).close();
        assertThatCode(cancellation::check).doesNotThrowAnyException();

        cancellation.cancel();
        cancellation.cancel();

        assertThat(calls).hasValue(1);
        assertThatThrownBy(cancellation::check).isInstanceOf(QueryCancelled.class);
    }

    @Test
    void callbackAddedAfterCancellationRunsAtOnce() {
        cancellation.cancel();

        cancellation.onCancel(calls::incrementAndGet);

        assertThat(calls).hasValue(1);
    }
}
