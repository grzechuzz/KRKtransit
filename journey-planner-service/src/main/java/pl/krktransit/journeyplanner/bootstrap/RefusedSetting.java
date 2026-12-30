package pl.krktransit.journeyplanner.bootstrap;

final class RefusedSetting extends IllegalArgumentException {
    static final String GRPC_TOKEN = "JOURNEY_PLANNER_GRPC_TOKEN";
    static final String SCHEDULE_TOKEN = "JOURNEY_PLANNER_SCHEDULE_TOKEN";
    static final String SCHEDULE_ADDRESS = "JOURNEY_PLANNER_SCHEDULE_ADDRESS";

    private final String setting;

    RefusedSetting(String setting) {
        super("Refused setting: " + setting);
        this.setting = setting;
    }

    String setting() {
        return setting;
    }
}
