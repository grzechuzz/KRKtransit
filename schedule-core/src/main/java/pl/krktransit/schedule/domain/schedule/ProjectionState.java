package pl.krktransit.schedule.domain.schedule;

public enum ProjectionState {
    NOT_READY, NO_CALENDAR, READY;

    public static final int CURRENT_FORMAT = 1;

    public static ProjectionState of(int plannerFormat, boolean hasDays) {
        if (plannerFormat != CURRENT_FORMAT) return NOT_READY;
        return hasDays ? READY : NO_CALENDAR;
    }
}
