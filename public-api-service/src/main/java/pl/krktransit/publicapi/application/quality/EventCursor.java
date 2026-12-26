package pl.krktransit.publicapi.application.quality;

import java.time.Instant;
import java.util.Objects;

public record EventCursor(Instant createdAfter, Long afterId) {
    public EventCursor { Objects.requireNonNull(createdAfter); }

    public boolean hasAfterId() { return afterId != null; }

    public static EventCursor from(Instant createdAfter) { return new EventCursor(createdAfter, null); }
}
