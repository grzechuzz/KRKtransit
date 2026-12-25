package pl.krktransit.stopevents.application.statistics;

public record StatisticsLoad(int inFlight, int maximum, long rejected) {}
