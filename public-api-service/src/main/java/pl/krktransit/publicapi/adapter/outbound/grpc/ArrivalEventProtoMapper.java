package pl.krktransit.publicapi.adapter.outbound.grpc;

import java.time.LocalDate;
import pl.krktransit.publicapi.application.quality.ArrivalPage;
import pl.krktransit.publicapi.application.quality.EventCursor;
import pl.krktransit.publicapi.application.quality.ObservedArrival;
import pl.krktransit.stopevents.contracts.v1.LineEvent;
import pl.krktransit.stopevents.contracts.v1.ListLineEventsRequest;
import pl.krktransit.stopevents.contracts.v1.ListLineEventsResponse;

final class ArrivalEventProtoMapper {
    private static final int PAGE_SIZE = 500;

    ListLineEventsRequest request(String cityId, String lineNumber, EventCursor after) {
        var request = ListLineEventsRequest.newBuilder().setCityId(cityId).setLineNumber(lineNumber)
                .setCreatedAfter(ProtoTimes.timestamp(after.createdAfter())).setPageSize(PAGE_SIZE);
        if (after.afterId() != null) request.setAfterId(after.afterId());
        return request.build();
    }

    ArrivalPage page(ListLineEventsResponse response, EventCursor after) {
        var arrivals = response.getEventsList().stream().filter(ArrivalEventProtoMapper::isComplete)
                .map(ArrivalEventProtoMapper::arrival).toList();
        return new ArrivalPage(arrivals, next(response, after), response.getHasMore());
    }

    private static EventCursor next(ListLineEventsResponse response, EventCursor after) {
        if (!response.hasNextCreatedAfter()) return after;
        var afterId = response.hasNextAfterId() ? Long.valueOf(response.getNextAfterId()) : null;
        return new EventCursor(ProtoTimes.instant(response.getNextCreatedAfter()), afterId);
    }

    private static boolean isComplete(LineEvent event) {
        return event.hasTripId() && event.hasServiceDate() && event.hasStopSequence() && event.hasEventTime();
    }

    private static ObservedArrival arrival(LineEvent event) {
        return new ObservedArrival(event.getTripId(), LocalDate.parse(event.getServiceDate()), event.getStopSequence(),
                ProtoTimes.instant(event.getEventTime()), event.getIsEstimated());
    }
}
