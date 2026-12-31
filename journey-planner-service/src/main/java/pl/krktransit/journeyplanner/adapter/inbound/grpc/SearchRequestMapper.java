package pl.krktransit.journeyplanner.adapter.inbound.grpc;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import pl.krktransit.journeyplanner.application.search.SearchEndpoint;
import pl.krktransit.journeyplanner.application.search.SearchRequest;
import pl.krktransit.journeyplanner.contracts.v1.Endpoint;
import pl.krktransit.journeyplanner.contracts.v1.Point;
import pl.krktransit.journeyplanner.contracts.v1.SearchJourneysRequest;
import pl.krktransit.journeyplanner.domain.ranking.Preference;
import pl.krktransit.journeyplanner.domain.routing.RoutingPolicy;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.timetable.GeoPoint;

final class SearchRequestMapper {
    private static final int LONGEST_IDENTIFIER = 32;
    private static final char FIRST_VISIBLE = '!';
    private static final char LAST_VISIBLE = '~';
    private static final double LATITUDE_LIMIT = 90;
    private static final double LONGITUDE_LIMIT = 180;
    private static final long FIRST_SECOND = -62_135_596_800L;
    private static final long LAST_SECOND = 253_402_300_799L;
    private static final int LAST_NANO = 999_999_999;
    private static final int MOST_TRANSFERS = RoutingPolicy.STANDARD.maximumTransfers();
    private static final int LONGEST_WALK_METERS = 1500;

    SearchRequest map(SearchJourneysRequest request) {
        requireWalkingLimit(request);
        return new SearchRequest(endpoint(request.getOrigin()), endpoint(request.getDestination()), time(request),
                mode(request), maximumTransfers(request), preference(request));
    }

    private static SearchEndpoint endpoint(Endpoint endpoint) {
        return switch (endpoint.getKindCase()) {
            case STOP_CODE -> new SearchEndpoint.StopCode(identifier(endpoint.getStopCode()));
            case STOP_GROUP -> new SearchEndpoint.StopGroup(identifier(endpoint.getStopGroup()));
            case POINT -> new SearchEndpoint.Point(location(endpoint.getPoint()));
            case KIND_NOT_SET -> throw new InvalidRequest(
                    "origin and destination each need a stop group, a stop code or a point");
        };
    }

    private static String identifier(String value) {
        if (value.isEmpty() || value.length() > LONGEST_IDENTIFIER
                || !value.chars().allMatch(SearchRequestMapper::isVisibleAscii)) {
            throw new InvalidRequest("a stop group or code needs 1 to 32 printable ASCII characters without spaces");
        }
        return value;
    }

    private static boolean isVisibleAscii(int character) {
        return character >= FIRST_VISIBLE && character <= LAST_VISIBLE;
    }

    private static GeoPoint location(Point point) {
        if (!(point.hasLatitude() && point.hasLongitude() && isWithin(point.getLatitude(), LATITUDE_LIMIT)
                && isWithin(point.getLongitude(), LONGITUDE_LIMIT))) {
            throw new InvalidRequest("a point needs a latitude within 90 and a longitude within 180 degrees");
        }
        return new GeoPoint(point.getLatitude(), point.getLongitude());
    }

    private static boolean isWithin(double degrees, double limit) {
        return Math.abs(degrees) <= limit;
    }

    private static Instant time(SearchJourneysRequest request) {
        if (!request.hasTime() || !isValid(request.getTime())) {
            throw new InvalidRequest("time is required and must be a valid timestamp");
        }
        return Instant.ofEpochSecond(request.getTime().getSeconds(), request.getTime().getNanos());
    }

    private static boolean isValid(Timestamp time) {
        return time.getSeconds() >= FIRST_SECOND && time.getSeconds() <= LAST_SECOND
                && time.getNanos() >= 0 && time.getNanos() <= LAST_NANO;
    }

    private static SearchMode mode(SearchJourneysRequest request) {
        if (!request.hasMode()) {
            return SearchMode.DEPART_AT;
        }
        return switch (request.getMode()) {
            case TIME_MODE_DEPART_AT -> SearchMode.DEPART_AT;
            case TIME_MODE_ARRIVE_BY -> SearchMode.ARRIVE_BY;
            case TIME_MODE_UNSPECIFIED, UNRECOGNIZED ->
                    throw new InvalidRequest("mode must be depart at or arrive by");
        };
    }

    private static Preference preference(SearchJourneysRequest request) {
        if (!request.hasPreference()) {
            return Preference.FASTEST;
        }
        return switch (request.getPreference()) {
            case PREFERENCE_FASTEST -> Preference.FASTEST;
            case PREFERENCE_FEWER_TRANSFERS -> Preference.FEWER_TRANSFERS;
            case PREFERENCE_LESS_WALKING -> Preference.LESS_WALKING;
            case PREFERENCE_UNSPECIFIED, UNRECOGNIZED -> throw new InvalidRequest("preference must be a known value");
        };
    }

    private static int maximumTransfers(SearchJourneysRequest request) {
        if (!request.hasMaximumTransfers()) {
            return MOST_TRANSFERS;
        }
        int transfers = request.getMaximumTransfers();
        if (transfers < 0 || transfers > MOST_TRANSFERS) {
            throw new InvalidRequest("maximum_transfers must be between 0 and " + MOST_TRANSFERS);
        }
        return transfers;
    }

    private static void requireWalkingLimit(SearchJourneysRequest request) {
        int meters = request.getMaximumWalkMeters();
        if (request.hasMaximumWalkMeters() && (meters < 0 || meters > LONGEST_WALK_METERS)) {
            throw new InvalidRequest("maximum_walk_meters must be between 0 and " + LONGEST_WALK_METERS);
        }
    }
}
