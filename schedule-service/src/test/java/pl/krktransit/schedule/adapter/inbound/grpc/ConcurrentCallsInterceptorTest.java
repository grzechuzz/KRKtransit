package pl.krktransit.schedule.adapter.inbound.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import io.grpc.Context;
import io.grpc.ForwardingServerCallListener;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.MetadataUtils;
import io.grpc.stub.StreamObserver;
import java.io.IOException;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import pl.krktransit.schedule.application.port.ScheduleReader;
import pl.krktransit.schedule.application.querying.LookupFailure;
import pl.krktransit.schedule.application.querying.QueryCancellation;
import pl.krktransit.schedule.application.querying.ResponseTooLarge;
import pl.krktransit.schedule.application.querying.ScheduleCatalog;
import pl.krktransit.schedule.application.querying.ScheduleQueries;
import pl.krktransit.schedule.application.querying.ScheduleVersionSummary;
import pl.krktransit.schedule.application.querying.ShapeContext;
import pl.krktransit.schedule.application.querying.TripContext;
import pl.krktransit.schedule.contracts.v1.FeedId;
import pl.krktransit.schedule.contracts.v1.GetCurrentHashRequest;
import pl.krktransit.schedule.contracts.v1.GetCurrentHashResponse;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsRequest;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsResponse;
import pl.krktransit.schedule.contracts.v1.GetLineRoutesRequest;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogRequest;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogResponse;
import pl.krktransit.schedule.contracts.v1.GetShapeRequest;
import pl.krktransit.schedule.contracts.v1.GetShapeResponse;
import pl.krktransit.schedule.contracts.v1.GetTripContextRequest;
import pl.krktransit.schedule.contracts.v1.GetTripContextResponse;
import pl.krktransit.schedule.contracts.v1.ListScheduleVersionsRequest;
import pl.krktransit.schedule.contracts.v1.ListScheduleVersionsResponse;
import pl.krktransit.schedule.contracts.v1.ScheduleServiceGrpc;
import pl.krktransit.schedule.domain.linepattern.LinePattern;
import pl.krktransit.schedule.domain.lineroute.RouteVariant;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;

@Timeout(30)
class ConcurrentCallsInterceptorTest {
    private static final Metadata.Key<String> ERROR_CODE =
            Metadata.Key.of("schedule-error-code", Metadata.ASCII_STRING_MARSHALLER);
    private static final String HASH = "a".repeat(64);
    private static final FeedId FEED = FeedId.newBuilder().setCityId("krakow").setSourceId("mpk").build();

    private final HeldEndpoint endpoint = new HeldEndpoint();
    private Server server;
    private ManagedChannel channel;
    private ScheduleServiceGrpc.ScheduleServiceFutureStub client;

    @BeforeEach
    void start() throws IOException {
        String name = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(name).directExecutor()
                .addService(ServerInterceptors.interceptForward(endpoint,
                        new BearerTokenInterceptor("test-token"), new ConcurrentCallsInterceptor(2)))
                .build().start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        var headers = new Metadata();
        headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer test-token");
        client = ScheduleServiceGrpc.newFutureStub(channel).withDeadlineAfter(5, TimeUnit.SECONDS)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    }

    @AfterEach
    void stop() throws InterruptedException {
        channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    @Test
    void sharesOneBudgetAcrossMethodsAndAcceptsCallsAfterCompletion() throws Exception {
        var hash = client.getCurrentHash(GetCurrentHashRequest.getDefaultInstance());
        var first = endpoint.take();
        var trip = client.getTripContext(GetTripContextRequest.getDefaultInstance());
        var second = endpoint.take();

        assertStatus(client.getShape(GetShapeRequest.getDefaultInstance()), Status.Code.RESOURCE_EXHAUSTED);
        assertThat(endpoint.pending).isEmpty();

        first.complete().run();
        assertThat(hash.get(5, TimeUnit.SECONDS).getHash()).isEqualTo("a".repeat(64));
        var shape = client.getShape(GetShapeRequest.getDefaultInstance());
        var third = endpoint.take();
        second.complete().run();
        third.complete().run();
        assertThat(trip.get(5, TimeUnit.SECONDS).getTripId()).isEqualTo("trip");
        assertThat(shape.get(5, TimeUnit.SECONDS).getShapeId()).isEqualTo("shape");
    }

    @Test
    void cancellationReleasesTheCallBudget() throws Exception {
        var cancelled = client.getCurrentHash(GetCurrentHashRequest.getDefaultInstance());
        endpoint.take();
        var other = client.getTripContext(GetTripContextRequest.getDefaultInstance());
        var second = endpoint.take();

        assertThat(cancelled.cancel(true)).isTrue();

        var replacement = client.getShape(GetShapeRequest.getDefaultInstance());
        var third = endpoint.take();
        second.complete().run();
        third.complete().run();
        assertThat(other.get(5, TimeUnit.SECONDS).getTripId()).isEqualTo("trip");
        assertThat(replacement.get(5, TimeUnit.SECONDS).getShapeId()).isEqualTo("shape");
    }

    @Test
    void applicationErrorsReleaseTheCallBudget() throws Exception {
        var failed = client.getCurrentHash(GetCurrentHashRequest.getDefaultInstance());
        var first = endpoint.take();
        var other = client.getTripContext(GetTripContextRequest.getDefaultInstance());
        var second = endpoint.take();

        first.observer().onError(Status.UNAVAILABLE.asRuntimeException());
        assertStatus(failed, Status.Code.UNAVAILABLE);

        var replacement = client.getShape(GetShapeRequest.getDefaultInstance());
        var third = endpoint.take();
        second.complete().run();
        third.complete().run();
        other.get(5, TimeUnit.SECONDS);
        replacement.get(5, TimeUnit.SECONDS);
    }

    @Test
    void rejectsUnauthenticatedCallsEvenWhenTheBudgetIsFull() throws Exception {
        client.getCurrentHash(GetCurrentHashRequest.getDefaultInstance());
        client.getTripContext(GetTripContextRequest.getDefaultInstance());

        var anonymous = ScheduleServiceGrpc.newFutureStub(channel).withDeadlineAfter(5, TimeUnit.SECONDS);
        assertStatus(anonymous.getShape(GetShapeRequest.getDefaultInstance()), Status.Code.UNAUTHENTICATED);
        assertThat(endpoint.pending).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"start", "message", "half-close", "ready", "cancel", "complete"})
    void unexpectedFailuresReleaseExactlyOnePlace(String phase) {
        var limiter = new ConcurrentCallsInterceptor(1);
        var failure = new IllegalStateException("handler failure");
        var delegate = new ServerCall.Listener<Object>() {
            private void failAt(String callback) { if (phase.equals(callback)) throw failure; }
            @Override public void onMessage(Object message) { failAt("message"); }
            @Override public void onHalfClose() { failAt("half-close"); }
            @Override public void onReady() { failAt("ready"); }
            @Override public void onCancel() { failAt("cancel"); }
            @Override public void onComplete() { failAt("complete"); }
        };
        ServerCallHandler<Object, Object> handler = (call, headers) -> {
            if (phase.equals("start")) throw failure;
            return delegate;
        };
        if (phase.equals("start")) {
            assertThatThrownBy(() -> limiter.interceptCall(call(), new Metadata(), handler)).isSameAs(failure);
        } else {
            var listener = limiter.interceptCall(call(), new Metadata(), handler);
            assertThatThrownBy(() -> {
                switch (phase) {
                    case "message" -> listener.onMessage(new Object());
                    case "half-close" -> listener.onHalfClose();
                    case "ready" -> listener.onReady();
                    case "cancel" -> listener.onCancel();
                    case "complete" -> listener.onComplete();
                    default -> throw new AssertionError(phase);
                }
            }).isSameAs(failure);
            if (!phase.equals("cancel") && !phase.equals("complete")) listener.onComplete();
        }

        ServerCallHandler<Object, Object> healthy = (call, headers) -> new ServerCall.Listener<>() {};
        var accepted = call();
        var admitted = limiter.interceptCall(accepted, new Metadata(), healthy);
        verify(accepted, never()).close(any(Status.class), any(Metadata.class));
        var rejected = call();
        limiter.interceptCall(rejected, new Metadata(), healthy);
        verify(rejected).close(argThat(status -> status.getCode() == Status.Code.RESOURCE_EXHAUSTED), any(Metadata.class));
        admitted.onComplete();
    }

    @Test
    void bothLimitsReportTheConcurrencyCode() throws Exception {
        client.getCurrentHash(GetCurrentHashRequest.getDefaultInstance());
        client.getTripContext(GetTripContextRequest.getDefaultInstance());
        assertConcurrencyRefusal(client.getShape(GetShapeRequest.getDefaultInstance()));

        try (var limited = new ProjectionServer()) {
            limited.startHeldRead();
            limited.startHeldRead();
            assertConcurrencyRefusal(limited.versions());
        }
    }

    @Test
    void thirdProjectionCallIsRejectedWhileExistingMethodsPass() throws Exception {
        try (var limited = new ProjectionServer()) {
            var catalog = limited.catalog();
            var catalogRead = limited.takeRead();
            var patterns = limited.patterns();
            var patternsRead = limited.takeRead();

            assertConcurrencyRefusal(limited.versions());
            assertConcurrencyRefusal(limited.catalog());
            assertConcurrencyRefusal(limited.patterns());
            assertStatus(limited.anonymous().listScheduleVersions(ListScheduleVersionsRequest.getDefaultInstance()),
                    Status.Code.UNAUTHENTICATED);
            assertThat(limited.reader.reads).isEmpty();
            limited.assertExistingMethodsPass();

            catalogRead.finish();
            patternsRead.finish();
            assertThat(catalog.get(5, TimeUnit.SECONDS).getHash()).isEqualTo(HASH);
            assertThat(patterns.get(5, TimeUnit.SECONDS).getHash()).isEqualTo(HASH);
        }
    }

    @ParameterizedTest
    @MethodSource("projectionOutcomes")
    void projectionPermitReturnsOnceAfterEveryOutcome(Runnable outcome, Status.Code expected) throws Exception {
        try (var limited = new ProjectionServer()) {
            var call = limited.versions();
            limited.takeRead().finish(outcome);

            assertStatus(call, expected);
            limited.awaitCallEnd();
            limited.assertExactlyTwoPlaces();
        }
    }

    private static Stream<Arguments> projectionOutcomes() {
        return Stream.of(
                outcome("success", () -> {}, Status.Code.OK),
                outcome("thrown exception", () -> { throw new IllegalStateException("handler failure"); },
                        Status.Code.UNKNOWN),
                outcome("mapped error", () -> { throw new LookupFailure(LookupFailure.Kind.UNKNOWN_FEED, "Unknown feed"); },
                        Status.Code.NOT_FOUND),
                outcome("RESPONSE_TOO_LARGE", () -> { throw new ResponseTooLarge(5_000_000); },
                        Status.Code.RESOURCE_EXHAUSTED));
    }

    private static Arguments outcome(String name, Runnable outcome, Status.Code expected) {
        return Arguments.of(Named.of(name, outcome), expected);
    }

    @Test
    void projectionPermitReturnsOnceAfterClientCancellation() throws Exception {
        try (var limited = new ProjectionServer()) {
            var call = limited.versions();
            var read = limited.takeRead();

            assertThat(call.cancel(true)).isTrue();
            read.awaitCancellation();
            read.finish();

            limited.awaitCallEnd();
            limited.assertExactlyTwoPlaces();
        }
    }

    @Test
    void projectionPermitReturnsOnceAfterDeadline() throws Exception {
        try (var limited = new ProjectionServer()) {
            var call = limited.client().withDeadlineAfter(1, TimeUnit.SECONDS)
                    .listScheduleVersions(ListScheduleVersionsRequest.getDefaultInstance());
            var read = limited.takeRead();

            assertStatus(call, Status.Code.DEADLINE_EXCEEDED);
            read.awaitCancellation();
            read.finish();

            limited.awaitCallEnd();
            limited.assertExactlyTwoPlaces();
        }
    }

    @Test
    void projectionPermitStaysTakenUntilCancelledWorkEnds() throws Exception {
        try (var limited = new ProjectionServer()) {
            var cancelled = limited.versions();
            var cancelledRead = limited.takeRead();
            var other = limited.versions();
            var otherRead = limited.takeRead();

            assertThat(cancelled.cancel(true)).isTrue();
            cancelledRead.awaitCancellation();
            limited.assertNoPlace();

            cancelledRead.finish();
            limited.awaitCallEnd();
            var replacement = limited.versions();
            var replacementRead = limited.takeRead();
            limited.assertNoPlace();

            otherRead.finish();
            replacementRead.finish();
            other.get(5, TimeUnit.SECONDS);
            replacement.get(5, TimeUnit.SECONDS);
        }
    }

    @SuppressWarnings("unchecked")
    private static ServerCall<Object, Object> call() { return mock(ServerCall.class); }

    private static void assertConcurrencyRefusal(Future<?> response) {
        var failure = assertThrows(ExecutionException.class, () -> response.get(5, TimeUnit.SECONDS)).getCause();
        assertThat(Status.fromThrowable(failure).getCode()).isEqualTo(Status.Code.RESOURCE_EXHAUSTED);
        assertThat(Status.fromThrowable(failure).getDescription()).isEqualTo("Maximum concurrent schedule RPCs reached");
        assertThat(Status.trailersFromThrowable(failure).get(ERROR_CODE)).isEqualTo("CONCURRENCY_LIMIT_REACHED");
    }

    private static void assertStatus(Future<?> response, Status.Code expected) throws Exception {
        if (expected == Status.Code.OK) {
            response.get(5, TimeUnit.SECONDS);
            return;
        }
        var failure = assertThrows(ExecutionException.class, () -> response.get(5, TimeUnit.SECONDS));
        assertThat(Status.fromThrowable(failure.getCause()).getCode()).isEqualTo(expected);
    }

    private record Pending(Runnable complete, StreamObserver<?> observer) {}

    private static final class HeldEndpoint extends ScheduleServiceGrpc.ScheduleServiceImplBase {
        private final Queue<Pending> pending = new ConcurrentLinkedQueue<>();

        Pending take() {
            var next = pending.poll();
            assertThat(next).as("request reached the service").isNotNull();
            return next;
        }

        private <T> void hold(T response, StreamObserver<T> observer) {
            pending.add(new Pending(() -> {
                observer.onNext(response);
                observer.onCompleted();
            }, observer));
        }

        @Override
        public void getCurrentHash(GetCurrentHashRequest request, StreamObserver<GetCurrentHashResponse> observer) {
            hold(GetCurrentHashResponse.newBuilder().setHash("a".repeat(64)).build(), observer);
        }

        @Override
        public void getTripContext(GetTripContextRequest request, StreamObserver<GetTripContextResponse> observer) {
            hold(GetTripContextResponse.newBuilder().setTripId("trip").build(), observer);
        }

        @Override
        public void getShape(GetShapeRequest request, StreamObserver<GetShapeResponse> observer) {
            hold(GetShapeResponse.newBuilder().setShapeId("shape").build(), observer);
        }
    }

    private static final class ProjectionServer implements AutoCloseable {
        private final HeldReader reader = new HeldReader();
        private final Semaphore endedCalls = new Semaphore(0);
        private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        private final Server server;
        private final ManagedChannel channel;

        ProjectionServer() throws IOException {
            String name = InProcessServerBuilder.generateName();
            var projectionLimit = ConcurrentCallsInterceptor.forMethods(2, List.of(
                    ScheduleServiceGrpc.getListScheduleVersionsMethod(), ScheduleServiceGrpc.getGetScheduleCatalogMethod(),
                    ScheduleServiceGrpc.getGetLinePatternsMethod()));
            server = InProcessServerBuilder.forName(name).executor(executor)
                    .addService(ServerInterceptors.interceptForward(new ScheduleGrpcEndpoint(new ScheduleQueries(reader)),
                            new BearerTokenInterceptor("test-token"), new ConcurrentCallsInterceptor(10),
                            new CallEndObserver(endedCalls), projectionLimit))
                    .build().start();
            channel = InProcessChannelBuilder.forName(name).build();
        }

        ScheduleServiceGrpc.ScheduleServiceFutureStub client() {
            var headers = new Metadata();
            headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer test-token");
            return anonymous().withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
        }

        ScheduleServiceGrpc.ScheduleServiceFutureStub anonymous() {
            return ScheduleServiceGrpc.newFutureStub(channel).withDeadlineAfter(20, TimeUnit.SECONDS);
        }

        Future<ListScheduleVersionsResponse> versions() {
            return client().listScheduleVersions(ListScheduleVersionsRequest.getDefaultInstance());
        }

        Future<GetScheduleCatalogResponse> catalog() {
            return client().getScheduleCatalog(
                    GetScheduleCatalogRequest.newBuilder().setFeedId(FEED).setHash(HASH).build());
        }

        Future<GetLinePatternsResponse> patterns() {
            return client().getLinePatterns(
                    GetLinePatternsRequest.newBuilder().setFeedId(FEED).setHash(HASH).setRouteId("route").build());
        }

        HeldRead startHeldRead() throws InterruptedException {
            versions();
            return takeRead();
        }

        HeldRead takeRead() throws InterruptedException {
            var read = reader.reads.poll(5, TimeUnit.SECONDS);
            assertThat(read).as("call reached the reader").isNotNull();
            return read;
        }

        void awaitCallEnd() throws InterruptedException {
            assertThat(endedCalls.tryAcquire(5, TimeUnit.SECONDS)).as("call ended on the server").isTrue();
        }

        void assertNoPlace() throws InterruptedException {
            assertConcurrencyRefusal(versions());
            awaitCallEnd();
        }

        void assertExactlyTwoPlaces() throws Exception {
            var first = versions();
            var firstRead = takeRead();
            var second = versions();
            var secondRead = takeRead();
            assertNoPlace();
            firstRead.finish();
            secondRead.finish();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
        }

        void assertExistingMethodsPass() throws Exception {
            var hash = client().getCurrentHash(GetCurrentHashRequest.newBuilder().setFeedId(FEED).build());
            var trip = client().getTripContext(
                    GetTripContextRequest.newBuilder().setHash(HASH).setTripId("trip").build());
            var shape = client().getShape(GetShapeRequest.newBuilder().setHash(HASH).setShapeId("shape").build());
            var routes = client().getLineRoutes(GetLineRoutesRequest.newBuilder().setLineNumber("line").build());
            assertThat(hash.get(5, TimeUnit.SECONDS).getHash()).isEqualTo(HASH);
            assertThat(trip.get(5, TimeUnit.SECONDS).getTripId()).isEqualTo("trip");
            assertThat(shape.get(5, TimeUnit.SECONDS).getShapeId()).isEqualTo("shape");
            assertThat(routes.get(5, TimeUnit.SECONDS).getDirectionsList()).isEmpty();
        }

        @Override
        public void close() throws InterruptedException {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
            server.shutdownNow();
            executor.shutdownNow();
            server.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private record CallEndObserver(Semaphore endedCalls) implements ServerInterceptor {
        @Override
        public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call,
                Metadata headers, ServerCallHandler<ReqT, RespT> next) {
            return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(next.startCall(call, headers)) {
                @Override
                public void onCancel() {
                    super.onCancel();
                    endedCalls.release();
                }

                @Override
                public void onComplete() {
                    super.onComplete();
                    endedCalls.release();
                }
            };
        }
    }

    private static final class HeldRead {
        private final CompletableFuture<Runnable> outcome = new CompletableFuture<>();
        private final CountDownLatch cancelled = new CountDownLatch(1);

        void hold() {
            Context.current().addListener(context -> cancelled.countDown(), Runnable::run);
            outcome.join().run();
        }

        void finish() { finish(() -> {}); }

        void finish(Runnable result) { outcome.complete(result); }

        void awaitCancellation() throws InterruptedException {
            assertThat(cancelled.await(5, TimeUnit.SECONDS)).as("server saw the cancellation").isTrue();
        }
    }

    private static final class HeldReader implements ScheduleReader {
        private final BlockingQueue<HeldRead> reads = new LinkedBlockingQueue<>();

        private void hold() {
            var read = new HeldRead();
            reads.add(read);
            read.hold();
        }

        @Override
        public List<ScheduleVersionSummary> availableVersions(QueryCancellation cancellation) {
            hold();
            return List.of();
        }

        @Override
        public ScheduleCatalog catalog(pl.krktransit.schedule.domain.feed.FeedId feed, ScheduleHash hash,
                                       QueryCancellation cancellation) {
            hold();
            return new ScheduleCatalog(hash, List.of(), List.of(), List.of());
        }

        @Override
        public List<LinePattern> linePatterns(pl.krktransit.schedule.domain.feed.FeedId feed, ScheduleHash hash,
                                              String routeId, List<String> serviceIds,
                                              QueryCancellation cancellation) {
            hold();
            return List.of();
        }

        @Override
        public ScheduleHash currentHash(pl.krktransit.schedule.domain.feed.FeedId feed) {
            return new ScheduleHash(HASH);
        }

        @Override
        public TripContext tripContext(ScheduleHash hash, String tripId) {
            return new TripContext(hash, tripId, "route", "line", null, null, null, 0, List.of());
        }

        @Override
        public ShapeContext shape(ScheduleHash hash, String shapeId) {
            return new ShapeContext(hash, shapeId, List.of());
        }

        @Override
        public List<RouteVariant> lineRouteVariants(String lineNumber) { return List.of(); }
    }
}
