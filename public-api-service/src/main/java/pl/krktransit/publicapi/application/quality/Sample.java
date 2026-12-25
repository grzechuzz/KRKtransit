package pl.krktransit.publicapi.application.quality;

import java.time.Instant;

public record Sample(TargetKey target, Instant sampledAt, SampleScope scope, Instant modelArrival, Instant operatorArrival,
                     Instant scheduledArrival) {
    public boolean precedes(ObservedArrival arrival) { return arrival.eventTime().isAfter(sampledAt); }

    public long errorSeconds(Instant predicted, ObservedArrival arrival) {
        return predicted.getEpochSecond() - arrival.eventTime().getEpochSecond();
    }
}
