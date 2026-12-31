package pl.krktransit.journeyplanner.domain.timetable;

public record GeoPoint(double latitude, double longitude) {
    public GeoPoint {
        if (!(Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180)) {
            throw new IllegalArgumentException("coordinates out of range");
        }
    }
}
