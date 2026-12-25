package pl.krktransit.stopevents.adapter.inbound.stream;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class StreamIdsTest {
    @Test
    void readsTheEntryTimeFromARedisStreamId() {
        assertThat(StreamIds.time("1798216020123-4")).hasValue(Instant.ofEpochMilli(1798216020123L));
    }

    @Test
    void ignoresTheInitialCursorAndMalformedIds() {
        assertThat(StreamIds.time("0-0")).isEmpty();
        assertThat(StreamIds.time("$")).isEmpty();
        assertThat(StreamIds.time("abc-1")).isEmpty();
    }
}
