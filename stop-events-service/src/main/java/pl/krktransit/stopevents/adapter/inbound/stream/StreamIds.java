package pl.krktransit.stopevents.adapter.inbound.stream;

import java.time.Instant;
import java.util.Optional;

final class StreamIds {
    private StreamIds() {}

    static Optional<Instant> time(String id) {
        return milliseconds(id).filter(StreamIds::isEntryTime).map(Instant::ofEpochMilli);
    }

    private static Optional<Long> milliseconds(String id) {
        int separator = id.indexOf('-');
        if (!hasTimePart(separator)) return Optional.empty();
        try { return Optional.of(Long.parseLong(id, 0, separator, 10)); }
        catch (NumberFormatException malformed) { return Optional.empty(); }
    }

    private static boolean hasTimePart(int separator) { return separator > 0; }

    private static boolean isEntryTime(long milliseconds) { return milliseconds > 0; }
}
