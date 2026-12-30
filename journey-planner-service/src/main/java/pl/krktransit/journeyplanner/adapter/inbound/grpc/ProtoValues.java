package pl.krktransit.journeyplanner.adapter.inbound.grpc;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import pl.krktransit.journeyplanner.contracts.v1.FeedId;

final class ProtoValues {
    private ProtoValues() {
    }

    static Timestamp timestamp(Instant instant) {
        return Timestamp.newBuilder().setSeconds(instant.getEpochSecond()).setNanos(instant.getNano()).build();
    }

    static FeedId feed(pl.krktransit.journeyplanner.domain.timetable.FeedId feed) {
        return FeedId.newBuilder().setCityId(feed.cityId()).setSourceId(feed.sourceId()).build();
    }
}
