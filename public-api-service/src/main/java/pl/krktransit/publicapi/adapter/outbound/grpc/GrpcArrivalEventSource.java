package pl.krktransit.publicapi.adapter.outbound.grpc;

import io.grpc.Channel;
import io.grpc.StatusRuntimeException;
import pl.krktransit.publicapi.application.quality.ArrivalEventSource;
import pl.krktransit.publicapi.application.quality.ArrivalEventsUnavailable;
import pl.krktransit.publicapi.application.quality.ArrivalPage;
import pl.krktransit.publicapi.application.quality.EventCursor;
import pl.krktransit.stopevents.contracts.v1.LineEventsServiceGrpc;
import pl.krktransit.stopevents.contracts.v1.LineEventsServiceGrpc.LineEventsServiceBlockingStub;

public final class GrpcArrivalEventSource implements ArrivalEventSource {
    private final GrpcCalls<LineEventsServiceBlockingStub> calls;
    private final ArrivalEventProtoMapper mapper = new ArrivalEventProtoMapper();

    public GrpcArrivalEventSource(Channel channel, GrpcCallSettings settings) {
        this.calls = new GrpcCalls<>(LineEventsServiceGrpc.newBlockingStub(channel), settings);
    }

    @Override
    public ArrivalPage page(String cityId, String lineNumber, EventCursor after) {
        try {
            return mapper.page(calls.next().listLineEvents(mapper.request(cityId, lineNumber, after)), after);
        } catch (StatusRuntimeException failure) {
            throw new ArrivalEventsUnavailable("Line events call failed with " + failure.getStatus().getCode(), failure);
        }
    }
}
