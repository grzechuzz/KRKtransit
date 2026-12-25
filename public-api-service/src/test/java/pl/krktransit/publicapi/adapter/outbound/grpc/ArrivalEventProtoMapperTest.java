package pl.krktransit.publicapi.adapter.outbound.grpc;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import pl.krktransit.publicapi.application.quality.EventCursor;
import pl.krktransit.publicapi.application.quality.ObservedArrival;
import pl.krktransit.stopevents.contracts.v1.LineEvent;
import pl.krktransit.stopevents.contracts.v1.ListLineEventsResponse;

class ArrivalEventProtoMapperTest {
    private static final Instant CREATED = Instant.parse("2026-12-25T12:00:00Z");
    private final ArrivalEventProtoMapper mapper = new ArrivalEventProtoMapper();

    @Test
    void requestsTheLineFromTheCursorIncludingTheLastIdWhenKnown() {
        var first = mapper.request("krakow", "139", EventCursor.from(CREATED));
        var next = mapper.request("krakow", "139", new EventCursor(CREATED, 42L));

        assertThat(first.getCityId()).isEqualTo("krakow");
        assertThat(first.getLineNumber()).isEqualTo("139");
        assertThat(first.hasAfterId()).isFalse();
        assertThat(ProtoTimes.instant(first.getCreatedAfter())).isEqualTo(CREATED);
        assertThat(next.getAfterId()).isEqualTo(42L);
    }

    @Test
    void mapsCompleteEventsAndAdvancesTheCursor() {
        var event = LineEvent.newBuilder().setTripId("krakow:mpk-bus:trip").setServiceDate("2026-12-25").setStopSequence(3)
                .setEventTime(ProtoTimes.timestamp(CREATED.plusSeconds(30))).setIsEstimated(true).build();
        var response = ListLineEventsResponse.newBuilder().addEvents(event).addEvents(LineEvent.newBuilder().setTripId("x"))
                .setNextCreatedAfter(ProtoTimes.timestamp(CREATED.plusSeconds(60))).setNextAfterId(7).setHasMore(true).build();

        var page = mapper.page(response, EventCursor.from(CREATED));

        assertThat(page.arrivals()).containsExactly(new ObservedArrival("krakow:mpk-bus:trip", LocalDate.parse("2026-12-25"), 3,
                CREATED.plusSeconds(30), true));
        assertThat(page.next()).isEqualTo(new EventCursor(CREATED.plusSeconds(60), 7L));
        assertThat(page.hasMore()).isTrue();
    }

    @Test
    void keepsTheCursorWhenNothingNewArrived() {
        var cursor = new EventCursor(CREATED, 5L);

        assertThat(mapper.page(ListLineEventsResponse.getDefaultInstance(), cursor).next()).isEqualTo(cursor);
    }
}
