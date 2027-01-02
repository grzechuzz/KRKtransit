package pl.krktransit.journeyplanner.adapter.inbound.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.BUS;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.DAY;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.TRAM;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.call;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.find;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.ride;
import static pl.krktransit.journeyplanner.support.SyntheticTimetable.version;

import io.grpc.ForwardingServerCall;
import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.ServerCallStreamObserver;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import pl.krktransit.journeyplanner.application.search.Notice;
import pl.krktransit.journeyplanner.application.search.Interruption;
import pl.krktransit.journeyplanner.application.search.SearchBudget;
import pl.krktransit.journeyplanner.application.search.SearchPool;
import pl.krktransit.journeyplanner.application.search.SearchRejected;
import pl.krktransit.journeyplanner.application.search.SearchResult;
import pl.krktransit.journeyplanner.application.search.SearchStatus;
import pl.krktransit.journeyplanner.application.search.SearchedRange;
import pl.krktransit.journeyplanner.contracts.v1.JourneyCard;
import pl.krktransit.journeyplanner.contracts.v1.NoticeType;
import pl.krktransit.journeyplanner.contracts.v1.RideLeg;
import pl.krktransit.journeyplanner.contracts.v1.RideStop;
import pl.krktransit.journeyplanner.contracts.v1.SearchJourneysResponse;
import pl.krktransit.journeyplanner.contracts.v1.TimeSource;
import pl.krktransit.journeyplanner.contracts.v1.Transfer;
import pl.krktransit.journeyplanner.contracts.v1.TransferState;
import pl.krktransit.journeyplanner.domain.routing.Journey;
import pl.krktransit.journeyplanner.domain.routing.Ride;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;
import pl.krktransit.journeyplanner.domain.timetable.BoardingRule;
import pl.krktransit.journeyplanner.domain.timetable.GeoPoint;
import pl.krktransit.journeyplanner.domain.timetable.Stop;
import pl.krktransit.journeyplanner.domain.timetable.StopVisit;
import pl.krktransit.journeyplanner.domain.timetable.Trip;
import pl.krktransit.journeyplanner.domain.timetable.TripFingerprint;
import pl.krktransit.journeyplanner.domain.timetable.TripId;
import pl.krktransit.journeyplanner.domain.timetable.TripTimes;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.MutableNanoTime;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

@Timeout(30)
class JourneyPlannerGrpcEndpointTest {
    private static final Instant BUILT = Instant.parse("2027-01-12T00:00:05.000000007Z");
    private static final Instant FROM = Instant.parse("2027-01-12T11:00:00Z");
    private static final Instant TO = Instant.parse("2027-01-12T13:00:00Z");
    private static final String SECRET = "stop-287-04";

    @Test
    void answerCarriesTheWholeJourneyWithItsTransfersAndNotices() {
        var timetable = new SyntheticTimetable()
                .trip("first", "52", call("A", "12:00"),
                        call("X", "12:10").boarding(BoardingRule.ON_REQUEST),
                        call("B", "12:20").alighting(BoardingRule.ON_REQUEST))
                .trip("second", "139", call("B", "12:22:59"), call("C", "12:30"))
                .trip("third", "501", call("C", "12:33"), call("D", "12:40", "12:41")).build();
        Trip first = find(timetable, "first");
        var journey = new Journey(List.of(ride(first, DAY, "A", "B"), ride(find(timetable, "second"), DAY, "B", "C"),
                ride(find(timetable, "third"), DAY, "C", "D")));
        var later = new Journey(List.of(ride(first, DAY, "X", "B")));
        var result = new SearchResult(SearchStatus.OK,
                List.of(new pl.krktransit.journeyplanner.domain.ranking.JourneyCard(journey, List.of(later))),
                List.of(new Notice(Notice.Type.CARRIER_TIMETABLE_UNAVAILABLE, TRAM, DAY)), Optional.of(BUILT), true,
                Optional.of(new SearchedRange(FROM, TO)), Optional.empty());

        SearchJourneysResponse response = answerTo(result);

        assertThat(response.getStatus())
                .isEqualTo(pl.krktransit.journeyplanner.contracts.v1.SearchStatus.SEARCH_STATUS_OK);
        assertThat(response.hasIncompleteRange() && response.getIncompleteRange()).isTrue();
        assertThat(instant(response.getSnapshotTime())).isEqualTo(BUILT);
        assertThat(instant(response.getSearchedFrom())).isEqualTo(FROM);
        assertThat(instant(response.getSearchedTo())).isEqualTo(TO);
        assertThat(response.getNotices(0).getType())
                .isEqualTo(NoticeType.NOTICE_TYPE_CARRIER_TIMETABLE_UNAVAILABLE);
        assertThat(response.getNotices(0).getFeedId().getCityId()).isEqualTo("krakow");
        assertThat(response.getNotices(0).getFeedId().getSourceId()).isEqualTo("mpk-tram");
        assertThat(response.getNotices(0).getServiceDate()).isEqualTo("2027-01-12");
        JourneyCard card = response.getCards(0);
        assertThat(card.getOtherDeparturesList()).singleElement()
                .satisfies(other -> assertThat(other.getRides(0).getStopsList())
                        .extracting(RideStop::getStopId).containsExactly("X", "B"));
        assertThat(card.getJourney().getRidesList()).hasSize(3);
        assertThat(card.getJourney().getTransfersList()).extracting(Transfer::getSlackSeconds).containsExactly(179, 180);
        assertThat(card.getJourney().getTransfersList()).extracting(Transfer::getState)
                .containsExactly(TransferState.TRANSFER_STATE_SHORT, TransferState.TRANSFER_STATE_OK);
        assertThat(card.getJourney().getTransfersList()).allSatisfy(transfer -> {
            assertThat(transfer.hasWalkSeconds()).isTrue();
            assertThat(transfer.getWalkSeconds()).isZero();
            assertThat(transfer.getScheduleBased()).isTrue();
        });
        assertRide(card.getJourney().getRides(0), first);
    }

    @Test
    void valuesAbsentFromTheTimetableStayAbsent() {
        VersionId version = version(BUS, "bare");
        Trip trip = new Trip(new TripId(version, "bare"), "1", Optional.empty(), Optional.empty(),
                List.of(bare(version, 0, "P"), bare(version, 1, "Q")),
                TripTimes.of(new int[] {100, 200}, new int[] {100, 200}), Set.of(DAY));
        var journey = new Journey(List.of(new Ride(trip, new ServiceDay(DAY), 0, 1)));
        var result = new SearchResult(SearchStatus.OK,
                List.of(new pl.krktransit.journeyplanner.domain.ranking.JourneyCard(journey, List.of())), List.of(),
                Optional.empty(), false, Optional.empty(), Optional.empty());

        SearchJourneysResponse response = answerTo(result);

        assertThat(response.hasSnapshotTime()).isFalse();
        assertThat(response.hasSearchedFrom()).isFalse();
        assertThat(response.hasSearchedTo()).isFalse();
        assertThat(response.hasIncompleteRange()).isTrue();
        RideLeg ride = response.getCards(0).getJourney().getRides(0);
        assertThat(ride.hasHeadsign()).isFalse();
        assertThat(ride.hasShapeId()).isFalse();
        RideStop stop = ride.getStops(0);
        assertThat(stop.hasStopCode()).isFalse();
        assertThat(stop.hasStopDesc()).isFalse();
        assertThat(stop.hasPoint()).isFalse();
        assertThat(stop.hasStopSequence()).isTrue();
        assertThat(stop.hasBoardingOnRequest()).isTrue();
        assertThat(stop.hasAlightingOnRequest()).isTrue();
        assertThat(response.getCards(0).getJourney().getTransfersList()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"NO_CONNECTION_IN_RANGE", "TIMETABLE_UNAVAILABLE", "DATE_OUT_OF_RANGE", "NO_WALKING_ACCESS",
            "SEARCH_LIMIT_REACHED", "STOP_NOT_SERVED"})
    void statusWithoutJourneysIsAnOkAnswer(SearchStatus status) {
        var notices = List.of(new Notice(Notice.Type.CARRIER_WITHOUT_TRIPS, BUS, DAY),
                new Notice(Notice.Type.CARRIER_NOT_COVERED, TRAM, LocalDate.of(2027, 1, 13)));

        SearchJourneysResponse response = answerTo(
                new SearchResult(status, List.of(), notices, Optional.of(BUILT), false, Optional.empty(),
                        Optional.empty()));

        assertThat(response.getStatus().name()).isEqualTo("SEARCH_STATUS_" + status.name());
        assertThat(response.getCardsList()).isEmpty();
        assertThat(response.getNoticesList()).extracting(notice -> notice.getType().name()).containsExactly(
                "NOTICE_TYPE_CARRIER_WITHOUT_TRIPS", "NOTICE_TYPE_CARRIER_NOT_COVERED");
    }

    @ParameterizedTest
    @CsvSource({"UNKNOWN_STOP, NOT_FOUND", "SAME_ORIGIN_AND_DESTINATION, INVALID_ARGUMENT"})
    void refusedSearchNamesItsCode(SearchRejected.Reason reason, Status.Code code) {
        try (var server = new PlannerServer((_, _) -> { throw new SearchRejected(reason); })) {
            assertFailure(() -> server.client().searchJourneys(PlannerServer.request()), code, reason.name());
        }
    }

    @Test
    void invalidRequestIsRefusedWithoutBeingSearched() {
        try (var server = new PlannerServer((_, _) -> { throw new AssertionError("searched"); })) {
            var request = PlannerServer.request().toBuilder().setMaximumTransfers(5).build();

            assertFailure(() -> server.client().searchJourneys(request), Status.Code.INVALID_ARGUMENT,
                    "INVALID_REQUEST");
            assertThat(server.pool.drainLoad().totals().searches()).isZero();
        }
    }

    @Test
    void fullQueueIsAnsweredPlannerBusy() throws InterruptedException {
        var release = new CountDownLatch(1);
        try (var server = new PlannerServer((_, _) -> {
            await(release);
            throw new SearchRejected(SearchRejected.Reason.UNKNOWN_STOP);
        })) {
            var held = IntStream.range(0, 6)
                    .mapToObj(_ -> server.futureClient().searchJourneys(PlannerServer.request())).toList();
            awaitAccepted(server.pool);

            assertFailure(() -> server.client().searchJourneys(PlannerServer.request()),
                    Status.Code.RESOURCE_EXHAUSTED, "PLANNER_BUSY");
            release.countDown();
            held.forEach(future -> assertThatThrownBy(() -> future.get(20, TimeUnit.SECONDS))
                    .hasMessageContaining("NOT_FOUND"));
        }
    }

    @Test
    void failedSearchSaysNothingAboutItsCause() {
        try (var server = new PlannerServer((_, _) -> { throw new IllegalStateException(SECRET); })) {
            assertFailure(() -> server.client().searchJourneys(PlannerServer.request()), Status.Code.INTERNAL,
                    "SEARCH_FAILED");
        }
    }

    @Test
    void cancelledCallMakesTheSearchStopAtItsNextCheck() throws InterruptedException {
        var started = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        try (var server = new PlannerServer((_, budget) -> {
            started.countDown();
            awaitSpent(budget);
            stopped.countDown();
            return limitReached();
        })) {
            var call = server.futureClient().searchJourneys(PlannerServer.request());
            assertThat(started.await(20, TimeUnit.SECONDS)).isTrue();

            call.cancel(true);

            assertThat(stopped.await(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void cancellationBeforeTheSearchIsAcceptedStillReachesIt() {
        var accepted = new CountDownLatch(1);
        var spent = new CompletableFuture<Boolean>();
        var call = new RecordedCall();
        call.cancelledAtOnce = true;
        try (var pool = new SearchPool((_, budget) -> {
            await(accepted);
            spent.complete(budget.interruption().isPresent());
            return limitReached();
        }, new MutableNanoTime())) {
            new JourneyPlannerGrpcEndpoint(pool, TransferPolicy.STANDARD)
                    .searchJourneys(PlannerServer.request(), call);
            accepted.countDown();

            assertThat(spent.orTimeout(20, TimeUnit.SECONDS).join()).isTrue();
        }
        assertThat(call.responses).isEmpty();
        assertThat(call.failures).isEmpty();
    }

    @Test
    void answerToACallCancelledWhileItIsSentIsDroppedQuietly() throws InterruptedException {
        var started = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var log = new RecordedLog();
        Logger root = Logger.getLogger("");
        root.addHandler(log);
        try (var server = new PlannerServer((_, _) -> {
            started.countDown();
            await(cancelled);
            return limitReached();
        }, new UnnoticedCancellation(cancelled))) {
            var call = server.futureClient().searchJourneys(PlannerServer.request());
            assertThat(started.await(20, TimeUnit.SECONDS)).isTrue();

            call.cancel(true);
            server.pool.close();

            assertThat(server.pool.drainLoad().totals().searches()).isEqualTo(1);
            assertThat(server.pool.drainLoad().totals().failed()).isZero();
        } finally {
            root.removeHandler(log);
        }
        assertThat(log.text()).isEmpty();
    }

    @Test
    void failureWhileSendingBecomesSearchFailedAndKeepsItsMessageOutOfTheLog() {
        var log = new RecordedLog();
        var call = new RecordedCall();
        call.brokenSend = new IllegalStateException(SECRET);
        Logger root = Logger.getLogger("");
        root.addHandler(log);
        try (var pool = new SearchPool((_, _) -> limitReached(), new MutableNanoTime())) {
            new JourneyPlannerGrpcEndpoint(pool, TransferPolicy.STANDARD)
                    .searchJourneys(PlannerServer.request(), call);
            pool.close();
            var totals = pool.drainLoad().totals();
            assertThat(totals.searches()).isEqualTo(1);
            assertThat(totals.failed()).isEqualTo(1);
        } finally {
            root.removeHandler(log);
        }

        assertThat(call.failures).singleElement().satisfies(failure -> {
            var status = Status.fromThrowable(failure);
            assertThat(status.getCode()).isEqualTo(Status.Code.INTERNAL);
            assertThat(status.getDescription()).doesNotContain(SECRET);
        });
        assertThat(log.text()).contains("IllegalStateException").doesNotContain(SECRET);
    }

    @Test
    void largestAnswerStaysBelowTheClientLimit() {
        var cards = IntStream.range(0, 5).mapToObj(card -> new pl.krktransit.journeyplanner.domain.ranking.JourneyCard(
                largestJourney(card, 0),
                IntStream.range(1, 4).mapToObj(departure -> largestJourney(card, departure)).toList())).toList();
        var notices = IntStream.range(0, 6)
                .mapToObj(_ -> new Notice(Notice.Type.CARRIER_TIMETABLE_UNAVAILABLE, TRAM, DAY)).toList();

        SearchJourneysResponse response = answerTo(new SearchResult(SearchStatus.OK, cards, notices,
                Optional.of(BUILT), true, Optional.of(new SearchedRange(FROM, TO)), Optional.empty()));

        System.out.println("largest response bytes=" + response.getSerializedSize());
        assertThat(response.getCardsList()).hasSize(5).allSatisfy(card -> {
            assertThat(card.getOtherDeparturesList()).hasSize(3);
            assertThat(card.getJourney().getRidesList()).hasSize(5)
                    .allSatisfy(ride -> assertThat(ride.getStopsList()).hasSize(60));
        });
        assertThat(response.getSerializedSize()).isLessThan(4 * 1024 * 1024);
    }

    private static Journey largestJourney(int card, int departure) {
        VersionId version = version(BUS, "largest");
        return new Journey(IntStream.range(0, 5).mapToObj(leg -> {
            var visits = IntStream.range(0, 60).mapToObj(call -> new StopVisit(1000 + call,
                    new Stop(version, padded("stop_" + leg + "_" + call, 32), Optional.of(padded("9999-" + call, 12)),
                            "Ł".repeat(40), Optional.of("ż".repeat(40)),
                            Optional.of(new GeoPoint(50.061_432_1, 19.937_654_3))),
                    BoardingRule.ON_REQUEST, BoardingRule.ON_REQUEST)).toList();
            int[] times = IntStream.range(0, 60).map(call -> 90_000 + leg * 4_000 + departure * 600 + call * 60)
                    .toArray();
            var trip = new Trip(new TripId(version, padded("trip_" + card + "_" + departure + "_" + leg, 64)),
                    "N999", Optional.of("Ś".repeat(40)), Optional.of(padded("shape_" + leg, 32)), visits,
                    TripTimes.of(times, times), Set.of(DAY));
            return new Ride(trip, new ServiceDay(DAY), 0, 59);
        }).toList());
    }

    private static String padded(String value, int length) {
        return value + "x".repeat(length - value.length());
    }

    private static StopVisit bare(VersionId version, int sequence, String stopId) {
        return new StopVisit(sequence, new Stop(version, stopId, Optional.empty(), "Stop", Optional.empty(),
                Optional.empty()), BoardingRule.ALLOWED, BoardingRule.ALLOWED);
    }

    private static void assertRide(RideLeg ride, Trip trip) {
        assertThat(ride.getTrip().getFeedId().getSourceId()).isEqualTo("mpk-bus");
        assertThat(ride.getTrip().getHash()).isEqualTo(trip.version().hash());
        assertThat(ride.getTrip().getServiceDate()).isEqualTo("2027-01-12");
        assertThat(ride.getTrip().getTripId()).isEqualTo("first");
        assertThat(ride.getTrip().getFingerprint())
                .isEqualTo(TripFingerprint.of(trip, new ServiceDay(DAY)).value());
        assertThat(ride.getLineNumber()).isEqualTo("52");
        assertThat(ride.getHeadsign()).isEqualTo("To B");
        assertThat(ride.getShapeId()).isEqualTo("shape-52");
        assertThat(ride.getStopsList()).extracting(RideStop::getStopSequence).containsExactly(1, 2, 3);
        assertThat(ride.getStopsList()).extracting(RideStop::getStopId).containsExactly("A", "X", "B");
        assertThat(ride.getStopsList()).extracting(RideStop::getBoardingOnRequest).containsExactly(false, true, false);
        assertThat(ride.getStopsList()).extracting(RideStop::getAlightingOnRequest).containsExactly(false, false, true);
        RideStop stop = ride.getStops(1);
        assertThat(stop.getStopCode()).isEqualTo("X");
        assertThat(stop.getStopName()).isEqualTo("Stop X");
        assertThat(stop.getPoint().getLatitude()).isEqualTo(50.06);
        assertThat(stop.getPoint().getLongitude()).isEqualTo(19.94);
        for (var time : List.of(stop.getArrival(), stop.getDeparture())) {
            assertThat(instant(time.getScheduled())).isEqualTo(new ServiceDay(DAY).at(12 * 3600 + 600));
            assertThat(time.getExpected()).isEqualTo(time.getScheduled());
            assertThat(time.getSource()).isEqualTo(TimeSource.TIME_SOURCE_SCHEDULE);
        }
    }

    private static SearchJourneysResponse answerTo(SearchResult result) {
        try (var server = new PlannerServer((_, _) -> result)) {
            return server.client().searchJourneys(PlannerServer.request());
        }
    }

    private static SearchResult limitReached() {
        return new SearchResult(SearchStatus.SEARCH_LIMIT_REACHED, List.of(), List.of(), Optional.empty(), true,
                Optional.empty(), Optional.of(Interruption.TIME_LIMIT));
    }

    private static void assertFailure(Runnable call, Status.Code code, String errorCode) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(StatusRuntimeException.class, failure -> {
            assertThat(failure.getStatus().getCode()).isEqualTo(code);
            assertThat(failure.getStatus().getDescription()).isNotBlank().doesNotContain(SECRET);
            assertThat(failure.getTrailers().get(
                    Metadata.Key.of("planner-error-code", Metadata.ASCII_STRING_MARSHALLER))).isEqualTo(errorCode);
        });
    }

    private static Instant instant(com.google.protobuf.Timestamp time) {
        return Instant.ofEpochSecond(time.getSeconds(), time.getNanos());
    }

    private static void awaitAccepted(SearchPool pool) throws InterruptedException {
        for (int attempt = 0; attempt < 2_000; attempt++) {
            var load = pool.drainLoad();
            if (load.inFlight() + load.queued() == 6) {
                return;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("six searches were not accepted");
    }

    private static void awaitSpent(SearchBudget budget) {
        long giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!budget.interruption().isPresent()) {
            if (System.nanoTime() > giveUp) {
                throw new AssertionError("the caller was never reported gone");
            }
            Thread.onSpinWait();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new AssertionError("latch was not released");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private record UnnoticedCancellation(CountDownLatch cancelled) implements ServerInterceptor {
        @Override
        public <Q, A> ServerCall.Listener<Q> interceptCall(ServerCall<Q, A> call, Metadata headers,
                                                          ServerCallHandler<Q, A> next) {
            var unaware = new ForwardingServerCall.SimpleForwardingServerCall<>(call) {
                @Override
                public boolean isCancelled() {
                    return false;
                }
            };
            return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(
                    next.startCall(unaware, headers)) {
                @Override
                public void onCancel() {
                    super.onCancel();
                    cancelled.countDown();
                }
            };
        }
    }

    private static final class RecordedCall extends ServerCallStreamObserver<SearchJourneysResponse> {
        private final List<SearchJourneysResponse> responses = new ArrayList<>();
        private final List<Throwable> failures = new ArrayList<>();
        private boolean cancelledAtOnce;
        private RuntimeException brokenSend;

        @Override
        public void setOnCancelHandler(Runnable handler) {
        }

        @Override
        public boolean isCancelled() {
            return cancelledAtOnce;
        }

        @Override
        public void onNext(SearchJourneysResponse response) {
            if (brokenSend != null) {
                throw brokenSend;
            }
            responses.add(response);
        }

        @Override
        public void onError(Throwable failure) {
            failures.add(failure);
        }

        @Override
        public void onCompleted() {
        }

        @Override
        public void setCompression(String compression) {
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setOnReadyHandler(Runnable handler) {
        }

        @Override
        public void request(int count) {
        }

        @Override
        public void setMessageCompression(boolean enable) {
        }

        @Override
        public void disableAutoInboundFlowControl() {
        }
    }

    private static final class RecordedLog extends Handler {
        private final StringBuffer text = new StringBuffer();

        @Override
        public void publish(LogRecord record) {
            text.append(record.getMessage()).append(record.getThrown()).append('\n');
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }

        private String text() {
            return text.toString();
        }
    }
}
