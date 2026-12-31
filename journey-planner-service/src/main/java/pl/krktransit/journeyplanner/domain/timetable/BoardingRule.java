package pl.krktransit.journeyplanner.domain.timetable;

import java.util.OptionalInt;

public enum BoardingRule {
    ALLOWED,
    ON_REQUEST,
    FORBIDDEN;

    private static final int REGULAR_TYPE = 0;
    private static final int ASK_THE_DRIVER_TYPE = 3;

    public static BoardingRule ofType(OptionalInt gtfsType) {
        if (gtfsType.isEmpty()) {
            return FORBIDDEN;
        }
        return switch (gtfsType.getAsInt()) {
            case REGULAR_TYPE -> ALLOWED;
            case ASK_THE_DRIVER_TYPE -> ON_REQUEST;
            default -> FORBIDDEN;
        };
    }

    public boolean allowed() {
        return this != FORBIDDEN;
    }

    public boolean onRequest() {
        return this == ON_REQUEST;
    }
}
