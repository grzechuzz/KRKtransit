package pl.krktransit.journeyplanner.application.search;

public final class PlannerBusy extends RuntimeException {
    PlannerBusy() {
        super("journey planner accepts no more searches now");
    }
}
