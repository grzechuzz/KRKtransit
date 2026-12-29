package pl.krktransit.schedule.application.querying;

import java.time.LocalDate;

public record ServiceDay(LocalDate date, int tripsCount) {}
