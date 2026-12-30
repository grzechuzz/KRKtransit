package pl.krktransit.journeyplanner.application.port;

import java.util.Objects;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;

public final class SourceFailure extends RuntimeException {
    public enum Kind { TEMPORARY, VERSION_GONE, RESPONSE_TOO_LARGE, NO_CALENDAR, CONFIGURATION }

    public enum Stage { LIST, CATALOG, LINE }

    private final Kind kind;
    private final String code;

    private SourceFailure(Kind kind, Stage stage, VersionId version, String routeId, String code) {
        super(describe(stage, version, routeId, code));
        this.kind = Objects.requireNonNull(kind, "kind");
        this.code = Objects.requireNonNull(code, "code");
    }

    public static SourceFailure ofListing(Kind kind, String code) {
        return new SourceFailure(kind, Stage.LIST, null, null, code);
    }

    public static SourceFailure ofCatalog(Kind kind, VersionId version, String code) {
        return new SourceFailure(kind, Stage.CATALOG, version, null, code);
    }

    public static SourceFailure ofLine(Kind kind, VersionId version, String routeId, String code) {
        return new SourceFailure(kind, Stage.LINE, version, routeId, code);
    }

    public Kind kind() {
        return kind;
    }

    public String code() {
        return code;
    }

    private static String describe(Stage stage, VersionId version, String routeId, String code) {
        StringBuilder text = new StringBuilder("schedule read failed: read=").append(stage);
        if (version != null) {
            text.append(" feed=").append(version.feed().name()).append(" hash=").append(version.hash());
        }
        if (routeId != null) {
            text.append(" route_id=").append(routeId);
        }
        return text.append(" code=").append(code).toString();
    }
}
