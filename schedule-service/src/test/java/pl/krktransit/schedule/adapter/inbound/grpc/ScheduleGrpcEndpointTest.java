package pl.krktransit.schedule.adapter.inbound.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import pl.krktransit.schedule.application.importing.ImportFailure;
import pl.krktransit.schedule.application.port.ScheduleReader;
import pl.krktransit.schedule.application.querying.GeometryPoint;
import pl.krktransit.schedule.application.querying.LookupFailure;
import pl.krktransit.schedule.application.querying.QueryCancellation;
import pl.krktransit.schedule.application.querying.ScheduleCatalog;
import pl.krktransit.schedule.application.querying.ScheduleQueries;
import pl.krktransit.schedule.application.querying.ScheduleVersionSummary;
import pl.krktransit.schedule.application.querying.ServiceDay;
import pl.krktransit.schedule.application.querying.ShapeContext;
import pl.krktransit.schedule.application.querying.TripContext;
import pl.krktransit.schedule.application.querying.TripStop;
import pl.krktransit.schedule.contracts.v1.FeedId;
import pl.krktransit.schedule.contracts.v1.GetCurrentHashRequest;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsRequest;
import pl.krktransit.schedule.contracts.v1.GetLineRoutesRequest;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogRequest;
import pl.krktransit.schedule.contracts.v1.GetShapeRequest;
import pl.krktransit.schedule.contracts.v1.GetTripContextRequest;
import pl.krktransit.schedule.contracts.v1.ListScheduleVersionsRequest;
import pl.krktransit.schedule.contracts.v1.ScheduleServiceGrpc;
import pl.krktransit.schedule.domain.linepattern.LinePattern;
import pl.krktransit.schedule.domain.linepattern.PatternStop;
import pl.krktransit.schedule.domain.linepattern.PatternTrip;
import pl.krktransit.schedule.domain.lineroute.RouteVariant;
import pl.krktransit.schedule.domain.schedule.BoardingType;
import pl.krktransit.schedule.domain.schedule.CalendarIssue;
import pl.krktransit.schedule.domain.schedule.ProjectionState;
import pl.krktransit.schedule.domain.schedule.Route;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;
import pl.krktransit.schedule.domain.schedule.Stop;

class ScheduleGrpcEndpointTest {
    private static final String HASH = "a".repeat(64);
    private static final String TRIP = "krakow:mpk:123";
    private static final String ROUTE = "krakow:mpk:route";
    private final StubReader reader = new StubReader();
    private Server server;
    private ManagedChannel channel;
    private ScheduleServiceGrpc.ScheduleServiceBlockingStub client;

    @BeforeEach
    void startServer() throws IOException {
        String name = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(name).directExecutor()
                .addService(new ScheduleGrpcEndpoint(new ScheduleQueries(reader))).build().start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        client = ScheduleServiceGrpc.newBlockingStub(channel).withDeadlineAfter(5, TimeUnit.SECONDS);
    }

    @AfterEach
    void stopServer() throws InterruptedException {
        channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    @Test
    void lineRoutesReturnAnEmptyListAndValidateTheLineNumber() {
        assertThat(client.getLineRoutes(GetLineRoutesRequest.newBuilder()
                .setLineNumber("198").build()).getDirectionsList()).isEmpty();
        for (String line : List.of("", "123456", "bad\u0000", "' OR 1=1")) {
            assertStatus(Status.Code.INVALID_ARGUMENT, () -> client.getLineRoutes(
                    GetLineRoutesRequest.newBuilder().setLineNumber(line).build()));
        }
    }

    @Test
    void readsCurrentHashForStructuredFeedIdentity() {
        var result = client.getCurrentHash(GetCurrentHashRequest.newBuilder()
                .setFeedId(FeedId.newBuilder().setCityId("krakow").setSourceId("mpk")).build());

        assertThat(result.getHash()).isEqualTo(HASH);
        assertThat(reader.feed).isEqualTo(new pl.krktransit.schedule.domain.feed.FeedId("krakow", "mpk"));
    }

    @Test
    void preservesZeroAndMissingOptionalTripValues() {
        var result = client.getTripContext(tripRequest());

        assertThat(result.getHash()).isEqualTo(HASH);
        assertThat(result.hasDirectionId()).isTrue();
        assertThat(result.getDirectionId()).isZero();
        assertThat(result.hasHeadsign()).isFalse();
        assertThat(result.hasShapeId()).isFalse();
        assertThat(result.getStopsList()).hasSize(2);
        assertThat(result.getStops(0).hasArrivalSeconds()).isTrue();
        assertThat(result.getStops(0).getArrivalSeconds()).isZero();
        assertThat(result.getStops(0).hasDepartureSeconds()).isTrue();
        assertThat(result.getStops(0).getDepartureSeconds()).isZero();
        assertThat(result.getStops(0).hasLatitude()).isTrue();
        assertThat(result.getStops(0).getLatitude()).isZero();
        assertThat(result.getStops(0).hasStopDesc()).isFalse();
        assertThat(result.getStops(1).getArrivalSeconds()).isEqualTo(90_000);
        assertThat(result.getStops(1).getDepartureSeconds()).isEqualTo(90_030);
        assertThat(result.getStops(1).getStopId()).isEqualTo(result.getStops(0).getStopId());
    }

    @Test
    void mapsOrderedShapePointsIncludingDuplicateSequences() {
        var result = client.getShape(GetShapeRequest.newBuilder().setHash(HASH)
                .setShapeId("krakow:mpk:shape").build());

        assertThat(result.getHash()).isEqualTo(HASH);
        assertThat(result.getPointsList()).hasSize(2);
        assertThat(result.getPoints(0).hasLatitude()).isTrue();
        assertThat(result.getPoints(0).getLatitude()).isZero();
        assertThat(result.getPoints(1).getSequence()).isEqualTo(result.getPoints(0).getSequence());
    }

    @Test
    void rejectsMissingFeedAndInvalidHash() {
        assertStatus(Status.Code.INVALID_ARGUMENT,
                () -> client.getCurrentHash(GetCurrentHashRequest.getDefaultInstance()));
        assertStatus(Status.Code.INVALID_ARGUMENT,
                () -> client.getTripContext(GetTripContextRequest.newBuilder().setHash("broken")
                        .setTripId(TRIP).build()));
    }

    @Test
    void mapsVersionsWithAllStatesZeroDaysAndIssue() {
        var feed = new pl.krktransit.schedule.domain.feed.FeedId("krakow", "mpk");
        var hash = new ScheduleHash(HASH);
        var published = Instant.parse("2026-10-17T12:00:00.000000123Z");
        var until = published.plusSeconds(86_400);
        var issues = Arrays.stream(CalendarIssue.values()).map(issue -> new ScheduleVersionSummary(feed, hash,
                published, until, 1, ProjectionState.NO_CALENDAR, List.of(), issue));
        reader.versions = Stream.concat(Stream.of(
                new ScheduleVersionSummary(feed, hash, published, null, 1, ProjectionState.READY,
                        List.of(new ServiceDay(LocalDate.of(2026, 1, 5), 0),
                                new ServiceDay(LocalDate.of(2026, 1, 6), 7)), null),
                new ScheduleVersionSummary(feed, hash, published, until, 0, ProjectionState.NOT_READY,
                        List.of(), null)), issues).toList();

        var versions = client.listScheduleVersions(ListScheduleVersionsRequest.getDefaultInstance())
                .getVersionsList();

        var ready = versions.get(0);
        assertThat(ready.getFeedId().getCityId()).isEqualTo("krakow");
        assertThat(ready.getFeedId().getSourceId()).isEqualTo("mpk");
        assertThat(ready.getHash()).isEqualTo(HASH);
        assertThat(ready.getPublishedAt().getSeconds()).isEqualTo(published.getEpochSecond());
        assertThat(ready.getPublishedAt().getNanos()).isEqualTo(123);
        assertThat(ready.hasAvailableUntil()).isFalse();
        assertThat(ready.getState()).isEqualTo(
                pl.krktransit.schedule.contracts.v1.ProjectionState.PROJECTION_STATE_READY);
        assertThat(ready.hasCalendarIssue()).isFalse();
        assertThat(ready.getDaysList()).extracting(day -> day.getDate(), day -> day.hasTripsCount(),
                day -> day.getTripsCount()).containsExactly(tuple("2026-01-05", true, 0), tuple("2026-01-06", true, 7));

        var outdated = versions.get(1);
        assertThat(outdated.hasProjectionFormat()).isTrue();
        assertThat(outdated.getProjectionFormat()).isZero();
        assertThat(outdated.getState()).isEqualTo(
                pl.krktransit.schedule.contracts.v1.ProjectionState.PROJECTION_STATE_NOT_READY);
        assertThat(outdated.getAvailableUntil().getSeconds()).isEqualTo(until.getEpochSecond());
        assertThat(outdated.getDaysList()).isEmpty();
        assertThat(outdated.hasCalendarIssue()).isFalse();

        assertThat(versions.subList(2, versions.size())).allSatisfy(version -> assertThat(version.getState())
                .isEqualTo(pl.krktransit.schedule.contracts.v1.ProjectionState.PROJECTION_STATE_NO_CALENDAR))
                .extracting(version -> version.getCalendarIssue().name())
                .containsExactlyElementsOf(Arrays.stream(CalendarIssue.values())
                        .map(issue -> "CALENDAR_ISSUE_" + issue.name()).toList());
    }

    @Test
    void mapsCatalogAndPatternsWithoutLosingZerosAbsencesOrRepeatedStops() {
        reader.catalog = new ScheduleCatalog(new ScheduleHash(HASH),
                List.of(new Route("zero", "0", 0), new Route("none", "1", null)),
                List.of(new Stop("zero", "Zero", "", "", 0.0, 0.0), new Stop("none", "None", null, null, null, null)),
                List.of(new ScheduleCatalog.Service("weekday", List.of(LocalDate.of(2026, 1, 5)))));
        var repeated = List.of(new PatternStop(0, "a", BoardingType.REGULAR, BoardingType.UNAVAILABLE),
                new PatternStop(1, "a", BoardingType.PHONE_AGENCY, BoardingType.REGULAR));
        reader.patterns = List.of(
                new LinePattern(repeated, null, null, List.of(
                        new PatternTrip("first", "weekday", List.of(0, 90_000), List.of(0, 90_000)))),
                new LinePattern(repeated, "", "shape", List.of(
                        new PatternTrip("second", "weekday", List.of(0, 90_000), List.of(0, 90_030)))));

        var catalog = client.getScheduleCatalog(catalogRequest().build());
        var patterns = client.getLinePatterns(patternsRequest().addServiceIds("weekday").build());

        assertThat(catalog.getHash()).isEqualTo(HASH);
        assertThat(catalog.getLines(0).hasRouteType()).isTrue();
        assertThat(catalog.getLines(0).getRouteType()).isZero();
        assertThat(catalog.getLines(1).hasRouteType()).isFalse();
        assertThat(catalog.getLines(1).getLineNumber()).isEqualTo("1");
        var zero = catalog.getStops(0);
        assertThat(List.of(zero.hasStopCode(), zero.hasStopDesc(), zero.hasLatitude(), zero.hasLongitude()))
                .containsOnly(true);
        var none = catalog.getStops(1);
        assertThat(List.of(none.hasStopCode(), none.hasStopDesc(), none.hasLatitude(), none.hasLongitude()))
                .containsOnly(false);
        assertThat(catalog.getServices(0).getServiceId()).isEqualTo("weekday");
        assertThat(catalog.getServices(0).getDatesList()).containsExactly("2026-01-05");

        assertThat(patterns.getHash()).isEqualTo(HASH);
        assertThat(patterns.getRouteId()).isEqualTo(ROUTE);
        var first = patterns.getPatterns(0);
        assertThat(first.hasHeadsign()).isFalse();
        assertThat(first.hasShapeId()).isFalse();
        assertThat(first.getStopsList()).extracting(stop -> stop.getStopId()).containsExactly("a", "a");
        assertThat(first.getStops(0).hasStopSequence()).isTrue();
        assertThat(first.getStops(0).getStopSequence()).isZero();
        assertThat(first.getStops(0).hasPickupType()).isTrue();
        assertThat(first.getStops(0).getPickupType()).isZero();
        assertThat(first.getStops(0).getDropOffType()).isEqualTo(1);
        assertThat(first.getStops(1).getPickupType()).isEqualTo(2);
        assertThat(first.getStops(1).hasDropOffType()).isTrue();
        assertThat(first.getTrips(0).getTripId()).isEqualTo("first");
        assertThat(first.getTrips(0).getServiceId()).isEqualTo("weekday");
        assertThat(first.getTrips(0).getArrivalSecondsList()).containsExactly(0, 90_000);
        assertThat(first.getTrips(0).getDepartureSecondsList()).isEmpty();
        var second = patterns.getPatterns(1);
        assertThat(second.hasHeadsign()).isTrue();
        assertThat(second.getShapeId()).isEqualTo("shape");
        assertThat(second.getTrips(0).getDepartureSecondsList()).containsExactly(0, 90_030);
        assertThat(reader.feed).isEqualTo(new pl.krktransit.schedule.domain.feed.FeedId("krakow", "mpk"));
        assertThat(reader.serviceIds).containsExactly("weekday");
    }

    @Test
    void rejectsInvalidProjectionRequestsBeforeStorage() {
        var invalid = List.<Runnable>of(
                () -> client.getScheduleCatalog(catalogRequest().clearFeedId().build()),
                () -> client.getScheduleCatalog(catalogRequest().setHash("broken").build()),
                () -> client.getScheduleCatalog(catalogRequest().clearHash().build()),
                () -> client.getLinePatterns(patternsRequest().clearFeedId().build()),
                () -> client.getLinePatterns(patternsRequest().setHash("A".repeat(64)).build()),
                () -> client.getLinePatterns(patternsRequest().clearRouteId().build()),
                () -> client.getLinePatterns(patternsRequest().setRouteId("bad\0id").build()),
                () -> client.getLinePatterns(patternsRequest().addServiceIds("weekday").addServiceIds("").build()),
                () -> client.getLinePatterns(patternsRequest().addServiceIds("bad\0id").build()));

        invalid.forEach(call -> assertStatus(Status.Code.INVALID_ARGUMENT, call));

        assertThat(reader.entityReads).isZero();
    }

    @ParameterizedTest
    @EnumSource(LookupFailure.Kind.class)
    void givesStableLookupFailureCodes(LookupFailure.Kind kind) {
        reader.lookupFailure = kind;

        var failure = assertThrows(StatusRuntimeException.class, () -> client.getTripContext(tripRequest()));

        Status.Code expected = switch (kind) {
            case UNKNOWN_FEED, ENTITY_NOT_FOUND -> Status.Code.NOT_FOUND;
            case NOT_PUBLISHED, VERSION_UNAVAILABLE, PROJECTION_NOT_READY, CALENDAR_UNAVAILABLE ->
                    Status.Code.FAILED_PRECONDITION;
        };
        assertThat(failure.getStatus().getCode()).isEqualTo(expected);
        assertThat(failure.getTrailers().get(Metadata.Key.of("schedule-error-code", Metadata.ASCII_STRING_MARSHALLER)))
                .isEqualTo(kind.name());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsNulBeforeCallingStorage(boolean shape) {
        String id = "krakow:mpk:bad\0id";
        if (shape) {
            assertStatus(Status.Code.INVALID_ARGUMENT, () -> client.getShape(
                    GetShapeRequest.newBuilder().setHash(HASH).setShapeId(id).build()));
        } else {
            assertStatus(Status.Code.INVALID_ARGUMENT, () -> client.getTripContext(
                    GetTripContextRequest.newBuilder().setHash(HASH).setTripId(id).build()));
        }
        assertThat(reader.entityReads).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"  krakow:mpk:001:02  ", "krakow:mpk:żółć"})
    void preservesNonblankIdentifiersWithoutTrimmingOrRestrictingThem(String id) {
        assertThat(client.getTripContext(GetTripContextRequest.newBuilder().setHash(HASH).setTripId(id).build())
                .getTripId()).isEqualTo(id);
        assertThat(client.getShape(GetShapeRequest.newBuilder().setHash(HASH).setShapeId(id).build())
                .getShapeId()).isEqualTo(id);
    }

    @ParameterizedTest
    @EnumSource(value = ImportFailure.Kind.class, names = {"PERSISTENCE", "VALIDATION"})
    void reportsStorageFailureWithoutExposingItsDetails(ImportFailure.Kind kind) {
        reader.storageFailure = kind;

        var calls = List.<Runnable>of(
                () -> client.getTripContext(tripRequest()),
                () -> client.listScheduleVersions(ListScheduleVersionsRequest.getDefaultInstance()),
                () -> client.getScheduleCatalog(catalogRequest().build()),
                () -> client.getLinePatterns(patternsRequest().build()));

        for (Runnable call : calls) {
            var failure = assertThrows(StatusRuntimeException.class, call::run);

            assertThat(failure.getStatus().getCode()).isEqualTo(
                    kind == ImportFailure.Kind.PERSISTENCE ? Status.Code.UNAVAILABLE : Status.Code.INTERNAL);
            assertThat(failure.getTrailers()
                    .get(Metadata.Key.of("schedule-error-code", Metadata.ASCII_STRING_MARSHALLER)))
                    .isEqualTo(kind == ImportFailure.Kind.PERSISTENCE ? "STORAGE_UNAVAILABLE" : "STORAGE_READ_FAILED");
            assertThat(failure.getStatus().getDescription()).doesNotContain("password");
        }
    }

    @Test
    void deadlineCancelsProjectionReads() throws InterruptedException {
        reader.waitsForCancellation = true;

        for (Consumer<ScheduleServiceGrpc.ScheduleServiceBlockingStub> call :
                List.<Consumer<ScheduleServiceGrpc.ScheduleServiceBlockingStub>>of(
                        stub -> stub.listScheduleVersions(ListScheduleVersionsRequest.getDefaultInstance()),
                        stub -> stub.getScheduleCatalog(catalogRequest().build()),
                        stub -> stub.getLinePatterns(patternsRequest().build()))) {
            assertStatus(Status.Code.DEADLINE_EXCEEDED,
                    () -> call.accept(client.withDeadlineAfter(300, TimeUnit.MILLISECONDS)));
            assertThat(reader.cancelledReads.tryAcquire(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private GetScheduleCatalogRequest.Builder catalogRequest() {
        return GetScheduleCatalogRequest.newBuilder()
                .setFeedId(FeedId.newBuilder().setCityId("krakow").setSourceId("mpk")).setHash(HASH);
    }

    private GetLinePatternsRequest.Builder patternsRequest() {
        return GetLinePatternsRequest.newBuilder()
                .setFeedId(FeedId.newBuilder().setCityId("krakow").setSourceId("mpk")).setHash(HASH).setRouteId(ROUTE);
    }

    private GetTripContextRequest tripRequest() {
        return GetTripContextRequest.newBuilder().setHash(HASH).setTripId(TRIP).build();
    }

    private void assertStatus(Status.Code expected, Runnable call) {
        assertThat(assertThrows(StatusRuntimeException.class, call::run).getStatus().getCode()).isEqualTo(expected);
    }

    private static final class StubReader implements ScheduleReader {
        @Override public java.util.List<RouteVariant> lineRouteVariants(String lineNumber) {
            return java.util.List.of();
        }

        private pl.krktransit.schedule.domain.feed.FeedId feed;
        private LookupFailure.Kind lookupFailure;
        private ImportFailure.Kind storageFailure;
        private int entityReads;
        private List<ScheduleVersionSummary> versions = List.of();
        private ScheduleCatalog catalog;
        private List<LinePattern> patterns = List.of();
        private List<String> serviceIds;
        private boolean waitsForCancellation;
        private final Semaphore cancelledReads = new Semaphore(0);

        @Override
        public ScheduleHash currentHash(pl.krktransit.schedule.domain.feed.FeedId feed) {
            this.feed = feed;
            return new ScheduleHash(HASH);
        }

        @Override
        public TripContext tripContext(ScheduleHash hash, String tripId) {
            entityReads++;
            if (lookupFailure != null) throw new LookupFailure(lookupFailure, "Missing schedule context");
            if (storageFailure != null) throw new ImportFailure(storageFailure, "secret password");
            return new TripContext(hash, tripId, "krakow:mpk:route", "123", 0, null, null, 2,
                    List.of(new TripStop("krakow:mpk:stop", "Start", null, 0.0, null, 1, 0, 0),
                            new TripStop("krakow:mpk:stop", "Start", "Again", null, null, 2, 90_000, 90_030)));
        }

        @Override
        public ShapeContext shape(ScheduleHash hash, String shapeId) {
            entityReads++;
            return new ShapeContext(hash, shapeId, List.of(new GeometryPoint(0, 0, 1), new GeometryPoint(50, 20, 1)));
        }

        @Override
        public List<ScheduleVersionSummary> availableVersions(QueryCancellation cancellation) {
            read(cancellation);
            return versions;
        }

        @Override
        public ScheduleCatalog catalog(pl.krktransit.schedule.domain.feed.FeedId feed, ScheduleHash hash,
                                       QueryCancellation cancellation) {
            this.feed = feed;
            read(cancellation);
            return catalog;
        }

        @Override
        public List<LinePattern> linePatterns(pl.krktransit.schedule.domain.feed.FeedId feed, ScheduleHash hash,
                                              String routeId, List<String> serviceIds,
                                              QueryCancellation cancellation) {
            this.feed = feed;
            this.serviceIds = serviceIds;
            read(cancellation);
            return patterns;
        }

        private void read(QueryCancellation cancellation) {
            if (waitsForCancellation) awaitCancellation(cancellation);
            entityReads++;
            if (storageFailure != null) throw new ImportFailure(storageFailure, "secret password");
        }

        private void awaitCancellation(QueryCancellation cancellation) {
            var cancelled = new CountDownLatch(1);
            try (var registration = cancellation.onCancel(cancelled::countDown)) {
                if (cancelled.await(5, TimeUnit.SECONDS)) cancelledReads.release();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            cancellation.check();
        }
    }
}
