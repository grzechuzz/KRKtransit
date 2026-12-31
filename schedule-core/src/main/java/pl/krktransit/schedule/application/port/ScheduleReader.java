package pl.krktransit.schedule.application.port;

import java.util.List;
import pl.krktransit.schedule.application.querying.QueryCancellation;
import pl.krktransit.schedule.application.querying.ScheduleCatalog;
import pl.krktransit.schedule.application.querying.ScheduleVersionSummary;
import pl.krktransit.schedule.application.querying.ShapeContext;
import pl.krktransit.schedule.application.querying.TripContext;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.linepattern.LinePattern;
import pl.krktransit.schedule.domain.lineroute.RouteVariant;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;

public interface ScheduleReader {
    List<RouteVariant> lineRouteVariants(String lineNumber);
    ScheduleHash currentHash(FeedId feed);
    TripContext tripContext(ScheduleHash hash, String tripId);
    ShapeContext shape(ScheduleHash hash, String shapeId);
    List<ScheduleVersionSummary> availableVersions(QueryCancellation cancellation);
    ScheduleCatalog catalog(FeedId feed, ScheduleHash hash, QueryCancellation cancellation);
    List<LinePattern> linePatterns(FeedId feed, ScheduleHash hash, String routeId, List<String> serviceIds,
                                   QueryCancellation cancellation);
}
