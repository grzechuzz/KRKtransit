package pl.krktransit.journeyplanner.adapter.inbound.grpc;

import java.time.Instant;
import pl.krktransit.journeyplanner.contracts.v1.Point;
import pl.krktransit.journeyplanner.contracts.v1.RideLeg;
import pl.krktransit.journeyplanner.contracts.v1.RideStop;
import pl.krktransit.journeyplanner.contracts.v1.StopTime;
import pl.krktransit.journeyplanner.contracts.v1.TimeSource;
import pl.krktransit.journeyplanner.contracts.v1.TripRef;
import pl.krktransit.journeyplanner.domain.routing.Ride;
import pl.krktransit.journeyplanner.domain.timetable.GeoPoint;
import pl.krktransit.journeyplanner.domain.timetable.Stop;
import pl.krktransit.journeyplanner.domain.timetable.StopVisit;
import pl.krktransit.journeyplanner.domain.timetable.TripFingerprint;

final class RideMapper {
    RideLeg map(Ride ride) {
        var response = RideLeg.newBuilder().setTrip(trip(ride)).setLineNumber(ride.trip().line());
        ride.trip().headsign().ifPresent(response::setHeadsign);
        ride.trip().shapeId().ifPresent(response::setShapeId);
        for (int call = ride.boarding(); call <= ride.alighting(); call++) {
            response.addStops(stop(ride, call));
        }
        return response.build();
    }

    private static TripRef trip(Ride ride) {
        return TripRef.newBuilder().setFeedId(ProtoValues.feed(ride.trip().feed()))
                .setHash(ride.trip().version().hash()).setServiceDate(ride.day().date().toString())
                .setTripId(ride.trip().id().value())
                .setFingerprint(TripFingerprint.of(ride.trip(), ride.day()).value()).build();
    }

    private static RideStop stop(Ride ride, int call) {
        StopVisit visit = ride.trip().visits().get(call);
        var response = RideStop.newBuilder().setStopSequence(visit.stopSequence())
                .setArrival(time(ride.day().at(ride.trip().times().arrival(call))))
                .setDeparture(time(ride.day().at(ride.trip().times().departure(call))))
                .setBoardingOnRequest(visit.boarding().onRequest())
                .setAlightingOnRequest(visit.alighting().onRequest());
        describe(response, visit.stop());
        return response.build();
    }

    private static void describe(RideStop.Builder response, Stop stop) {
        response.setStopId(stop.stopId()).setStopName(stop.name());
        stop.code().ifPresent(response::setStopCode);
        stop.description().ifPresent(response::setStopDesc);
        stop.point().ifPresent(point -> response.setPoint(point(point)));
    }

    private static Point point(GeoPoint point) {
        return Point.newBuilder().setLatitude(point.latitude()).setLongitude(point.longitude()).build();
    }

    private static StopTime time(Instant scheduled) {
        var timestamp = ProtoValues.timestamp(scheduled);
        return StopTime.newBuilder().setScheduled(timestamp).setExpected(timestamp)
                .setSource(TimeSource.TIME_SOURCE_SCHEDULE).build();
    }
}
