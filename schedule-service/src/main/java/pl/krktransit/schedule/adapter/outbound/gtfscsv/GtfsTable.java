package pl.krktransit.schedule.adapter.outbound.gtfscsv;

import java.util.List;

enum GtfsTable {
    ROUTES("routes.txt", List.of("route_id", "route_short_name"), "route_type"),
    STOPS("stops.txt", List.of("stop_id", "stop_name", "stop_code", "stop_desc", "stop_lat", "stop_lon")),
    TRIPS("trips.txt", List.of("trip_id", "route_id", "service_id", "direction_id", "trip_headsign", "shape_id")),
    STOP_TIMES("stop_times.txt",
            List.of("trip_id", "stop_sequence", "stop_id", "arrival_time", "departure_time"),
            "pickup_type", "drop_off_type"),
    SHAPES("shapes.txt", List.of("shape_id", "shape_pt_lat", "shape_pt_lon", "shape_pt_sequence")),
    CALENDAR("calendar.txt",
            List.of("service_id", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
                    "start_date", "end_date")),
    CALENDAR_DATES("calendar_dates.txt", List.of("service_id", "date", "exception_type"));

    private final String filename;
    private final List<String> requiredColumns;
    private final List<String> optionalColumns;

    GtfsTable(String filename, List<String> requiredColumns, String... optionalColumns) {
        this.filename = filename;
        this.requiredColumns = requiredColumns;
        this.optionalColumns = List.of(optionalColumns);
    }

    String filename() { return filename; }
    List<String> requiredColumns() { return requiredColumns; }
    List<String> optionalColumns() { return optionalColumns; }
    boolean requiresFile() { return this != CALENDAR && this != CALENDAR_DATES; }
    boolean requiresRows() { return requiresFile() && this != SHAPES; }
}
