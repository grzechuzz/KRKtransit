package pl.krktransit.journeyplanner.application.timetable;

import pl.krktransit.journeyplanner.application.port.SourceFailure;

final class RefreshFailureLog {
    private static final System.Logger LOG = System.getLogger(RefreshFailureLog.class.getName());

    private RefreshFailureLog() {
    }

    static void write(RefreshStage stage, RuntimeException failure) {
        FailureSite site = FailureSite.of(failure);
        LOG.log(System.Logger.Level.WARNING, "Timetable refresh failed: stage=" + stage + " exception=" + site.type()
                + " at=" + site.place() + timetableData(failure));
    }

    private static String timetableData(RuntimeException failure) {
        boolean ownText = failure instanceof SourceFailure || failure instanceof TimetableTooLarge;
        return ownText ? " " + failure.getMessage() : "";
    }
}
