package pl.krktransit.journeyplanner.application.timetable;

public enum DayState {
    WITH_TRIPS, WITHOUT_TRIPS, NOT_COVERED, NOT_LOADED;

    public boolean isLoaded() {
        return this == WITH_TRIPS || this == WITHOUT_TRIPS;
    }
}
