package pl.krktransit.journeyplanner.adapter.inbound.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import pl.krktransit.journeyplanner.application.search.SearchEndpoint;
import pl.krktransit.journeyplanner.application.search.SearchRequest;
import pl.krktransit.journeyplanner.contracts.v1.Endpoint;
import pl.krktransit.journeyplanner.contracts.v1.Point;
import pl.krktransit.journeyplanner.contracts.v1.Preference;
import pl.krktransit.journeyplanner.contracts.v1.SearchJourneysRequest;
import pl.krktransit.journeyplanner.contracts.v1.TimeMode;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.timetable.GeoPoint;

class SearchRequestMapperTest {
    private static final String ENDPOINTS = "origin and destination each need a stop group, a stop code or a point";
    private static final String IDENTIFIER = "a stop group or code needs 1 to 32 printable ASCII characters without spaces";
    private static final String POINT = "a point needs a latitude within 90 and a longitude within 180 degrees";
    private static final String TIME = "time is required and must be a valid timestamp";
    private static final String MODE = "mode must be depart at or arrive by";
    private static final String PREFERENCE = "preference must be a known value";
    private static final String TRANSFERS = "maximum_transfers must be between 0 and 4";
    private static final String WALK = "maximum_walk_meters must be between 0 and 1500";

    private final SearchRequestMapper mapper = new SearchRequestMapper();

    static Stream<Arguments> invalidRequests() {
        return Stream.of(
                row("no origin", request -> request.clearOrigin(), ENDPOINTS),
                row("no destination", request -> request.clearDestination(), ENDPOINTS),
                row("origin without a kind", request -> request.setOrigin(Endpoint.getDefaultInstance()), ENDPOINTS),
                row("empty stop code", request -> request.setOrigin(code("")), IDENTIFIER),
                row("empty stop group", request -> request.setDestination(group("")), IDENTIFIER),
                row("code of 33 characters", request -> request.setOrigin(code("x".repeat(33))), IDENTIFIER),
                row("group of 33 characters", request -> request.setOrigin(group("x".repeat(33))), IDENTIFIER),
                row("code with a space", request -> request.setOrigin(code("secret 1")), IDENTIFIER),
                row("code with a control character", request -> request.setOrigin(code("secret\n")), IDENTIFIER),
                row("code outside ASCII", request -> request.setOrigin(code("łąka")), IDENTIFIER),
                row("point without latitude", request -> request.setOrigin(point(Point.newBuilder()
                        .setLongitude(19.9))), POINT),
                row("point without longitude", request -> request.setOrigin(point(Point.newBuilder()
                        .setLatitude(50.1))), POINT),
                row("latitude not a number", request -> request.setOrigin(point(Double.NaN, 19.9)), POINT),
                row("infinite longitude", request -> request.setOrigin(point(50, Double.POSITIVE_INFINITY)), POINT),
                row("latitude above 90", request -> request.setOrigin(point(90.001, 19.9)), POINT),
                row("longitude below -180", request -> request.setOrigin(point(50, -180.001)), POINT),
                row("no time", request -> request.clearTime(), TIME),
                row("time after year 9999", request -> request.setTime(timestamp(253_402_300_800L, 0)), TIME),
                row("time before year 1", request -> request.setTime(timestamp(-62_135_596_801L, 0)), TIME),
                row("negative nanos", request -> request.setTime(timestamp(0, -1)), TIME),
                row("a whole second of nanos", request -> request.setTime(timestamp(0, 1_000_000_000)), TIME),
                row("unspecified mode", request -> request.setMode(TimeMode.TIME_MODE_UNSPECIFIED), MODE),
                row("unknown mode", request -> request.setModeValue(9), MODE),
                row("unspecified preference",
                        request -> request.setPreference(Preference.PREFERENCE_UNSPECIFIED), PREFERENCE),
                row("unknown preference", request -> request.setPreferenceValue(9), PREFERENCE),
                row("negative transfers", request -> request.setMaximumTransfers(-1), TRANSFERS),
                row("five transfers", request -> request.setMaximumTransfers(5), TRANSFERS),
                row("negative walk", request -> request.setMaximumWalkMeters(-1), WALK),
                row("walk of 1501 metres", request -> request.setMaximumWalkMeters(1501), WALK));
    }

    @ParameterizedTest
    @MethodSource("invalidRequests")
    void invalidRequestIsRefusedWithAFixedDescription(UnaryOperator<SearchJourneysRequest.Builder> change,
                                                      String description) {
        assertThatThrownBy(() -> mapper.map(change.apply(valid()).build()))
                .isInstanceOf(InvalidRequest.class).hasMessage(description);
    }

    @Test
    void absentFieldsTakeTheirDefaults() {
        SearchRequest mapped = mapper.map(valid().build());

        assertThat(mapped.mode()).isEqualTo(SearchMode.DEPART_AT);
        assertThat(mapped.preference())
                .isEqualTo(pl.krktransit.journeyplanner.domain.ranking.Preference.FASTEST);
        assertThat(mapped.maximumTransfers()).isEqualTo(4);
        assertThat(mapped.origin()).isEqualTo(new SearchEndpoint.StopCode("A-01"));
        assertThat(mapped.destination()).isEqualTo(new SearchEndpoint.StopGroup("B"));
        assertThat(mapped.time()).isEqualTo(Instant.ofEpochSecond(1_800_000_000, 5));
    }

    @Test
    void givenFieldsAreKept() {
        SearchRequest mapped = mapper.map(valid().setMode(TimeMode.TIME_MODE_ARRIVE_BY)
                .setPreference(Preference.PREFERENCE_FEWER_TRANSFERS).setDestination(point(-90, 180)).build());

        assertThat(mapped.mode()).isEqualTo(SearchMode.ARRIVE_BY);
        assertThat(mapped.preference())
                .isEqualTo(pl.krktransit.journeyplanner.domain.ranking.Preference.FEWER_TRANSFERS);
        assertThat(mapped.destination()).isEqualTo(new SearchEndpoint.Point(new GeoPoint(-90, 180)));
        assertThat(mapper.map(valid().setPreference(Preference.PREFERENCE_LESS_WALKING).build()).preference())
                .isEqualTo(pl.krktransit.journeyplanner.domain.ranking.Preference.LESS_WALKING);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 4})
    void transferLimitIsAcceptedAtBothEnds(int transfers) {
        assertThat(mapper.map(valid().setMaximumTransfers(transfers).build()).maximumTransfers()).isEqualTo(transfers);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1500})
    void walkingLimitIsAcceptedAtBothEnds(int meters) {
        assertThat(mapper.map(valid().setMaximumWalkMeters(meters).build())).isEqualTo(mapper.map(valid().build()));
    }

    @Test
    void identifiersOf32PrintableCharactersAreAccepted() {
        String longest = "!~".repeat(16);

        assertThat(mapper.map(valid().setOrigin(code(longest)).setDestination(group(longest)).build()).origin())
                .isEqualTo(new SearchEndpoint.StopCode(longest));
    }

    private static Arguments row(String name, UnaryOperator<SearchJourneysRequest.Builder> change,
                                 String description) {
        return Arguments.of(Named.of(name, change), description);
    }

    private static SearchJourneysRequest.Builder valid() {
        return SearchJourneysRequest.newBuilder().setOrigin(code("A-01")).setDestination(group("B"))
                .setTime(timestamp(1_800_000_000, 5));
    }

    private static Endpoint code(String code) {
        return Endpoint.newBuilder().setStopCode(code).build();
    }

    private static Endpoint group(String group) {
        return Endpoint.newBuilder().setStopGroup(group).build();
    }

    private static Endpoint point(double latitude, double longitude) {
        return point(Point.newBuilder().setLatitude(latitude).setLongitude(longitude));
    }

    private static Endpoint point(Point.Builder point) {
        return Endpoint.newBuilder().setPoint(point).build();
    }

    private static Timestamp timestamp(long seconds, int nanos) {
        return Timestamp.newBuilder().setSeconds(seconds).setNanos(nanos).build();
    }
}
