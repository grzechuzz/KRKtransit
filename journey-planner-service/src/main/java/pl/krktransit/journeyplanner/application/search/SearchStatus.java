package pl.krktransit.journeyplanner.application.search;

public enum SearchStatus {
    OK,
    NO_CONNECTION_IN_RANGE,
    TIMETABLE_UNAVAILABLE,
    DATE_OUT_OF_RANGE,
    NO_WALKING_ACCESS,
    SEARCH_LIMIT_REACHED,
    STOP_NOT_SERVED
}
