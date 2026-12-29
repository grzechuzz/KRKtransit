package pl.krktransit.schedule.domain.schedule;

public enum BoardingType {
    REGULAR(0), UNAVAILABLE(1), PHONE_AGENCY(2), COORDINATE_WITH_DRIVER(3);

    private final int code;

    BoardingType(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static BoardingType of(int code) {
        for (BoardingType type : values()) {
            if (type.code == code) return type;
        }
        return UNAVAILABLE;
    }
}
