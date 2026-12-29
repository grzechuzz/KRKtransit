package pl.krktransit.schedule.adapter.inbound.grpc;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import pl.krktransit.schedule.application.querying.ScheduleCatalog;
import pl.krktransit.schedule.application.querying.ScheduleVersionSummary;
import pl.krktransit.schedule.contracts.v1.CalendarIssue;
import pl.krktransit.schedule.contracts.v1.CatalogLine;
import pl.krktransit.schedule.contracts.v1.CatalogService;
import pl.krktransit.schedule.contracts.v1.CatalogStop;
import pl.krktransit.schedule.contracts.v1.FeedId;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsResponse;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogResponse;
import pl.krktransit.schedule.contracts.v1.LinePattern;
import pl.krktransit.schedule.contracts.v1.ListScheduleVersionsResponse;
import pl.krktransit.schedule.contracts.v1.PatternStop;
import pl.krktransit.schedule.contracts.v1.PatternTrip;
import pl.krktransit.schedule.contracts.v1.ProjectionState;
import pl.krktransit.schedule.contracts.v1.ScheduleVersion;
import pl.krktransit.schedule.contracts.v1.ServiceDay;
import pl.krktransit.schedule.domain.schedule.Route;
import pl.krktransit.schedule.domain.schedule.Stop;

final class ProjectionResponseMapper {
    ListScheduleVersionsResponse versions(List<ScheduleVersionSummary> versions) {
        return ListScheduleVersionsResponse.newBuilder()
                .addAllVersions(versions.stream().map(this::version).toList()).build();
    }

    GetScheduleCatalogResponse catalog(ScheduleCatalog catalog) {
        return GetScheduleCatalogResponse.newBuilder().setHash(catalog.hash().value())
                .addAllLines(catalog.lines().stream().map(this::line).toList())
                .addAllStops(catalog.stops().stream().map(this::stop).toList())
                .addAllServices(catalog.services().stream().map(this::service).toList()).build();
    }

    GetLinePatternsResponse linePatterns(String hash, String routeId,
                                         List<pl.krktransit.schedule.domain.linepattern.LinePattern> patterns) {
        return GetLinePatternsResponse.newBuilder().setHash(hash).setRouteId(routeId)
                .addAllPatterns(patterns.stream().map(this::pattern).toList()).build();
    }

    private ScheduleVersion version(ScheduleVersionSummary source) {
        var version = ScheduleVersion.newBuilder()
                .setFeedId(FeedId.newBuilder()
                        .setCityId(source.feed().cityId()).setSourceId(source.feed().sourceId()))
                .setHash(source.hash().value()).setPublishedAt(timestamp(source.publishedAt()))
                .setProjectionFormat(source.projectionFormat()).setState(state(source.state()))
                .addAllDays(source.days().stream().map(this::day).toList());
        if (source.availableUntil() != null) version.setAvailableUntil(timestamp(source.availableUntil()));
        if (source.calendarIssue() != null) version.setCalendarIssue(issue(source.calendarIssue()));
        return version.build();
    }

    private static Timestamp timestamp(Instant instant) {
        return Timestamp.newBuilder().setSeconds(instant.getEpochSecond()).setNanos(instant.getNano()).build();
    }

    private static ProjectionState state(pl.krktransit.schedule.domain.schedule.ProjectionState state) {
        return switch (state) {
            case NOT_READY -> ProjectionState.PROJECTION_STATE_NOT_READY;
            case NO_CALENDAR -> ProjectionState.PROJECTION_STATE_NO_CALENDAR;
            case READY -> ProjectionState.PROJECTION_STATE_READY;
        };
    }

    private static CalendarIssue issue(pl.krktransit.schedule.domain.schedule.CalendarIssue issue) {
        return switch (issue) {
            case MISSING_FILES -> CalendarIssue.CALENDAR_ISSUE_MISSING_FILES;
            case INVALID_CONTENT -> CalendarIssue.CALENDAR_ISSUE_INVALID_CONTENT;
            case CONFLICTING_ENTRIES -> CalendarIssue.CALENDAR_ISSUE_CONFLICTING_ENTRIES;
            case RANGE_TOO_LONG -> CalendarIssue.CALENDAR_ISSUE_RANGE_TOO_LONG;
            case NO_DATES -> CalendarIssue.CALENDAR_ISSUE_NO_DATES;
            case TOO_MANY_SERVICE_DAYS -> CalendarIssue.CALENDAR_ISSUE_TOO_MANY_SERVICE_DAYS;
        };
    }

    private ServiceDay day(pl.krktransit.schedule.application.querying.ServiceDay source) {
        return ServiceDay.newBuilder().setDate(source.date().toString()).setTripsCount(source.tripsCount()).build();
    }

    private CatalogLine line(Route source) {
        var line = CatalogLine.newBuilder().setRouteId(source.id()).setLineNumber(source.lineNumber());
        if (source.routeType() != null) line.setRouteType(source.routeType());
        return line.build();
    }

    private CatalogStop stop(Stop source) {
        var stop = CatalogStop.newBuilder().setStopId(source.id()).setStopName(source.name());
        if (source.code() != null) stop.setStopCode(source.code());
        if (source.description() != null) stop.setStopDesc(source.description());
        if (source.latitude() != null) stop.setLatitude(source.latitude());
        if (source.longitude() != null) stop.setLongitude(source.longitude());
        return stop.build();
    }

    private CatalogService service(ScheduleCatalog.Service source) {
        return CatalogService.newBuilder().setServiceId(source.id())
                .addAllDates(source.dates().stream().map(LocalDate::toString).toList()).build();
    }

    private LinePattern pattern(pl.krktransit.schedule.domain.linepattern.LinePattern source) {
        var pattern = LinePattern.newBuilder()
                .addAllStops(source.stops().stream().map(this::patternStop).toList())
                .addAllTrips(source.trips().stream().map(this::patternTrip).toList());
        if (source.headsign() != null) pattern.setHeadsign(source.headsign());
        if (source.shapeId() != null) pattern.setShapeId(source.shapeId());
        return pattern.build();
    }

    private PatternStop patternStop(pl.krktransit.schedule.domain.linepattern.PatternStop source) {
        return PatternStop.newBuilder().setStopSequence(source.sequence()).setStopId(source.stopId())
                .setPickupType(source.pickup().code()).setDropOffType(source.dropOff().code()).build();
    }

    private PatternTrip patternTrip(pl.krktransit.schedule.domain.linepattern.PatternTrip source) {
        return PatternTrip.newBuilder().setTripId(source.tripId()).setServiceId(source.serviceId())
                .addAllArrivalSeconds(source.arrivalSeconds())
                .addAllDepartureSeconds(source.departureSeconds()).build();
    }
}
