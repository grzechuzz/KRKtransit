package pl.krktransit.journeyplanner.application.timetable;

import java.util.Arrays;

public record FailureSite(String type, String place) {
    private static final String OWN_CODE = "pl.krktransit.";
    private static final String UNKNOWN = "unknown";

    public static FailureSite of(Throwable failure) {
        String type = failure.getClass().getName();
        StackTraceElement[] frames = failure.getStackTrace();
        return new FailureSite(type, Arrays.stream(frames).filter(frame -> isOwnCode(frame, type)).findFirst()
                .or(() -> Arrays.stream(frames).findFirst()).map(FailureSite::describe).orElse(UNKNOWN));
    }

    private static boolean isOwnCode(StackTraceElement frame, String failureType) {
        return frame.getClassName().startsWith(OWN_CODE) && !frame.getClassName().equals(failureType);
    }

    private static String describe(StackTraceElement frame) {
        return frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber();
    }
}
