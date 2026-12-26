package pl.krktransit.publicapi.application.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.krktransit.publicapi.application.vehicles.VehicleStopStatus.IN_TRANSIT_TO;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import pl.krktransit.publicapi.application.schedule.FeedId;
import pl.krktransit.publicapi.application.schedule.LineRoutes;
import pl.krktransit.publicapi.application.schedule.ScheduleLookups;
import pl.krktransit.publicapi.application.schedule.ScheduleSource;
import pl.krktransit.publicapi.application.schedule.Shape;
import pl.krktransit.publicapi.application.schedule.TripStop;
import pl.krktransit.publicapi.application.schedule.TripStops;
import pl.krktransit.publicapi.application.schedule.TripSummaries;
import pl.krktransit.publicapi.application.schedule.TripSummary;
import pl.krktransit.publicapi.application.upcoming.OperatorForecast;
import pl.krktransit.publicapi.application.upcoming.OperatorForecast.ForecastedStop;
import pl.krktransit.publicapi.application.upcoming.PredictedDelays;
import pl.krktransit.publicapi.application.vehicles.LiveVehicles;
import pl.krktransit.publicapi.application.vehicles.PositionSnapshot;
import pl.krktransit.publicapi.application.vehicles.StopProgress;
import pl.krktransit.publicapi.application.vehicles.VehiclePosition;
import pl.krktransit.publicapi.support.MutableClock;

class QualitySamplerTest {
    private static final FeedId BUS = new FeedId("krakow", "mpk-bus");
    private static final String TRIP = "krakow:mpk-bus:trip";
    private static final String OTHER = "krakow:mpk-bus:other";
    private static final LocalDate DATE = LocalDate.parse("2026-11-02");
    private static final Instant OBSERVED = Instant.parse("2026-11-02T12:00:00Z");
    private static final String MODEL = "lightgbm-test";
    private final MutableClock clock = new MutableClock(OBSERVED);
    private final Schedule schedule = new Schedule();
    private final List<VehiclePosition> vehicles = new ArrayList<>();
    private final Events events = new Events();
    private final List<String> predicted = new ArrayList<>();
    private boolean forecastsAvailable = true;
    private Duration predictionTime = Duration.ZERO;

    @Test
    void comparesModelOperatorAndScheduleOnTheSameSampleAgainstTheDetectedArrival() {
        trip(TRIP);
        var sampler = sampler(60, 100);

        sampler.cycle();
        events.arrive(TRIP, 3, scheduled(3).plusSeconds(90), false);
        clock.advance(Duration.ofMinutes(1));
        sampler.cycle();
        var snapshot = sampler.drain();

        var first = new SampleScope(MODEL, "139", 1);
        assertThat(snapshot.errors()).containsEntry(new ErrorKey(ForecastSource.ML, first), new ErrorSummary(1, -30, 30, 30))
                .containsEntry(new ErrorKey(ForecastSource.ZTP, first), new ErrorSummary(1, 30, 30, 30))
                .containsEntry(new ErrorKey(ForecastSource.SCHEDULE, first), new ErrorSummary(1, -90, 90, 90));
        assertThat(snapshot.counts().resolved()).isEqualTo(1);
        assertThat(snapshot.counts().sampled()).isEqualTo(9);
        assertThat(snapshot.counts().pending()).isEqualTo(8);
    }

    @Test
    void aStopThatAlreadyHasAnArrivalIsNotSampledAgain() {
        trip(TRIP);
        var sampler = sampler(60, 100);
        events.arrive(TRIP, 3, OBSERVED.minusSeconds(5), false);

        sampler.cycle();

        assertThat(sampler.drain().counts().sampled()).isEqualTo(4);
    }

    @Test
    void anArrivalNotAfterTheSampleIsLateAndNeverCountedAsAnError() {
        trip(TRIP);
        var sampler = sampler(60, 100);
        sampler.cycle();
        events.arrive(TRIP, 3, OBSERVED, false);

        sampler.cycle();
        var snapshot = sampler.drain();

        assertThat(snapshot.errors()).isEmpty();
        assertThat(snapshot.counts().lateEvent()).isEqualTo(1);
    }

    @Test
    void anEstimatedArrivalKeepsTheSampleUntilTheMeasuredCorrection() {
        trip(TRIP);
        var sampler = sampler(60, 100);
        sampler.cycle();
        events.arrive(TRIP, 3, scheduled(3).plusSeconds(60), true);
        sampler.cycle();
        events.arrive(TRIP, 3, scheduled(3).plusSeconds(90), false);

        sampler.cycle();
        var snapshot = sampler.drain();

        assertThat(snapshot.errors()).containsEntry(new ErrorKey(ForecastSource.ML, new SampleScope(MODEL, "139", 1)),
                new ErrorSummary(1, -30, 30, 30));
        assertThat(snapshot.counts().resolved()).isEqualTo(1);
        assertThat(snapshot.counts().estimated()).isZero();
    }

    @Test
    void samplesWhoseArrivalStayedEstimatedAreCountedAsEstimatedWhenTheyExpire() {
        trip(TRIP);
        var sampler = sampler(60, 100);
        sampler.cycle();
        events.arrive(TRIP, 3, scheduled(3).plusSeconds(90), true);
        sampler.cycle();
        clock.advance(Duration.ofMinutes(91));
        vehicles.clear();

        sampler.cycle();
        var snapshot = sampler.drain();

        assertThat(snapshot.errors()).isEmpty();
        assertThat(snapshot.counts().estimated()).isEqualTo(1);
        assertThat(snapshot.counts().expired()).isEqualTo(8);
        assertThat(snapshot.counts().pending()).isZero();
    }

    @Test
    void anArrivalOfAnotherServiceDateDoesNotResolveTheSample() {
        trip(TRIP);
        var sampler = sampler(60, 100);
        sampler.cycle();
        events.arrive(TRIP, DATE.minusDays(1), 3, scheduled(3).plusSeconds(90), false);

        sampler.cycle();

        assertThat(sampler.drain().counts().resolved()).isZero();
    }

    @Test
    void samplesWithoutAnOperatorForecastAreUnpairedButKeepTheirCoverage() {
        trip(TRIP);
        forecastsAvailable = false;
        var sampler = sampler(60, 100);

        sampler.cycle();
        var snapshot = sampler.drain();

        assertThat(snapshot.counts().unpaired()).isEqualTo(5);
        assertThat(snapshot.counts().pending()).isZero();
        assertThat(snapshot.coverage()).containsEntry(new SampleScope(MODEL, "139", 1), new Coverage(1, 1, 0, 0));
    }

    @Test
    void samplesExpireAfterTheMaximumAgeAndThePendingLimitDropsTheRest() {
        trip(TRIP);
        var sampler = sampler(60, 2);

        sampler.cycle();
        clock.advance(Duration.ofMinutes(91));
        vehicles.clear();
        sampler.cycle();
        var snapshot = sampler.drain();

        assertThat(snapshot.counts().dropped()).isEqualTo(3);
        assertThat(snapshot.counts().expired()).isEqualTo(2);
        assertThat(snapshot.counts().pending()).isZero();
    }

    @Test
    void aTripBudgetRotatesSoNoTripIsSkippedEveryCycle() {
        trip(TRIP);
        trip(OTHER);
        var sampler = sampler(1, 100);

        sampler.cycle();
        clock.advance(Duration.ofMinutes(1));
        sampler.cycle();

        assertThat(predicted).containsExactly(OTHER, TRIP);
        assertThat(sampler.drain().counts().skipped()).isEqualTo(2);
    }

    @Test
    void tripsLeftWhenTheCycleRunsOutOfTimeAreSkipped() {
        trip(TRIP);
        trip(OTHER);
        predictionTime = Duration.ofSeconds(50);
        var sampler = sampler(60, 100);

        sampler.cycle();

        assertThat(predicted).containsExactly(OTHER);
        assertThat(sampler.drain().counts().skipped()).isEqualTo(1);
    }

    @Test
    void theSampleIsTakenAfterBothForecastsSoAnArrivalDuringTheCallsIsLate() {
        trip(TRIP);
        predictionTime = Duration.ofSeconds(20);
        var sampler = sampler(60, 100);
        sampler.cycle();
        events.arrive(TRIP, 3, OBSERVED.plusSeconds(10), false);

        sampler.cycle();
        var snapshot = sampler.drain();

        assertThat(snapshot.errors()).isEmpty();
        assertThat(snapshot.counts().lateEvent()).isEqualTo(1);
    }

    @Test
    void unavailableArrivalEventsDoNotStopSampling() {
        trip(TRIP);
        events.unavailable = true;
        var sampler = sampler(60, 100);

        sampler.cycle();

        assertThat(sampler.drain().counts().sampled()).isEqualTo(5);
    }

    @Test
    void drainingStartsANewWindow() {
        trip(TRIP);
        var sampler = sampler(60, 100);
        sampler.cycle();

        sampler.drain();

        assertThat(sampler.drain().counts().sampled()).isZero();
    }

    @Test
    void aTimeBudgetAdvancesTheRotationOnlyByTheTripsItSampled() {
        trip(TRIP);
        trip(OTHER);
        predictionTime = Duration.ofSeconds(50);
        var sampler = sampler(60, 100);

        sampler.cycle();
        sampler.cycle();

        assertThat(predicted).containsExactly(OTHER, TRIP);
    }

    @Test
    void theLineOrderRotatesSoATimeBudgetDoesNotAlwaysMissTheSameLine() {
        var sampler = sampler(Set.of("139", "163"), 60, 100);

        sampler.cycle();
        sampler.cycle();

        assertThat(events.lines).containsExactly("139", "163", "163", "139");
    }

    private QualitySampler sampler(int tripsPerCycle, int maximumPending) {
        return sampler(Set.of("139"), tripsPerCycle, maximumPending);
    }

    private QualitySampler sampler(Set<String> lines, int tripsPerCycle, int maximumPending) {
        var positions = new PositionSnapshot(() -> List.copyOf(vehicles), Duration.ofMillis(1), clock);
        var settings = new QualitySettings("krakow", lines, tripsPerCycle, maximumPending, Duration.ofMinutes(90),
                Duration.ofMinutes(2), Duration.ofSeconds(45));
        return new QualitySampler(new LiveVehicles(positions, schedule), positions, new ScheduleLookups(schedule),
                request -> {
                    predicted.add(request.tripId());
                    clock.advance(predictionTime);
                    return new PredictedDelays(request.targetSequences().stream().collect(Collectors.toMap(s -> s, s -> 60)), MODEL);
                }, tripId -> forecastsAvailable ? forecast() : OperatorForecast.NONE, events, settings, clock);
    }

    private void trip(String tripId) {
        schedule.trips.put(tripId, new TripStops(tripId, "139",
                IntStream.rangeClosed(1, 8).mapToObj(QualitySamplerTest::stop).toList()));
        vehicles.add(new VehiclePosition(BUS, tripId, "DN04" + vehicles.size(), 50.06, 19.94, null, OBSERVED,
                new StopProgress(null, 3, IN_TRANSIT_TO)));
    }

    private static OperatorForecast forecast() {
        return new OperatorForecast(IntStream.rangeClosed(1, 8)
                .mapToObj(sequence -> new ForecastedStop(sequence, null, scheduled(sequence).plusSeconds(120))).toList());
    }

    private static TripStop stop(int sequence) {
        int seconds = 13 * 3600 + sequence * 60;
        return new TripStop("krakow:mpk-bus:s" + sequence, "s" + sequence, null, null, null, sequence, seconds, seconds);
    }

    private static Instant scheduled(int sequence) { return Instant.parse("2026-11-02T12:00:00Z").plusSeconds(sequence * 60L); }

    private static final class Events implements ArrivalEventSource {
        private final List<ObservedArrival> waiting = new ArrayList<>();
        private final List<String> lines = new ArrayList<>();
        private boolean unavailable;

        void arrive(String tripId, int sequence, Instant at, boolean estimated) { arrive(tripId, DATE, sequence, at, estimated); }

        void arrive(String tripId, LocalDate date, int sequence, Instant at, boolean estimated) {
            waiting.add(new ObservedArrival(tripId, date, sequence, at, estimated));
        }

        @Override
        public ArrivalPage page(String cityId, String lineNumber, EventCursor after) {
            lines.add(lineNumber);
            if (unavailable) throw new ArrivalEventsUnavailable("down", null);
            var page = new ArrivalPage(List.copyOf(waiting), after, false);
            waiting.clear();
            return page;
        }
    }

    private static final class Schedule implements ScheduleSource {
        private final Map<String, TripStops> trips = new HashMap<>();

        @Override public LineRoutes lineRoutes(String lineNumber) { return new LineRoutes(List.of()); }

        @Override public Optional<String> currentHash(FeedId feed) { return Optional.of("hash"); }

        @Override
        public TripSummaries tripSummaries(String hash, Set<String> tripIds) {
            var found = tripIds.stream().filter(trips::containsKey)
                    .collect(Collectors.toMap(tripId -> tripId, tripId -> new TripSummary("139", "Centrum", "shape")));
            return new TripSummaries(found, Set.of());
        }

        @Override public Optional<TripStops> tripStops(String hash, String tripId) { return Optional.ofNullable(trips.get(tripId)); }

        @Override public Optional<Shape> shape(String hash, String shapeId) { return Optional.empty(); }
    }
}
