package pl.krktransit.publicapi.application.quality;

public record QualityCounts(long sampled, long resolved, long estimated, long lateEvent, long unpaired, long expired,
                            long dropped, long skipped, int pending) {}
