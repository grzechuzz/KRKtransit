package pl.krktransit.publicapi.application.quality;

public record ErrorSummary(int count, long sumSeconds, long sumAbsoluteSeconds, long p95AbsoluteSeconds) {}
