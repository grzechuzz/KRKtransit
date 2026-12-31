package pl.krktransit.journeyplanner.support;

import com.google.protobuf.Timestamp;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import pl.krktransit.journeyplanner.domain.timetable.BoardingRule;
import pl.krktransit.journeyplanner.domain.timetable.Stop;
import pl.krktransit.journeyplanner.domain.timetable.StopVisit;
import pl.krktransit.journeyplanner.domain.timetable.Timetable;
import pl.krktransit.journeyplanner.domain.timetable.Trip;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.schedule.contracts.v1.CalendarIssue;
import pl.krktransit.schedule.contracts.v1.CatalogLine;
import pl.krktransit.schedule.contracts.v1.CatalogService;
import pl.krktransit.schedule.contracts.v1.CatalogStop;
import pl.krktransit.schedule.contracts.v1.FeedId;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsRequest;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsResponse;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogRequest;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogResponse;
import pl.krktransit.schedule.contracts.v1.LinePattern;
import pl.krktransit.schedule.contracts.v1.ListScheduleVersionsRequest;
import pl.krktransit.schedule.contracts.v1.ListScheduleVersionsResponse;
import pl.krktransit.schedule.contracts.v1.PatternStop;
import pl.krktransit.schedule.contracts.v1.PatternTrip;
import pl.krktransit.schedule.contracts.v1.ProjectionState;
import pl.krktransit.schedule.contracts.v1.ScheduleServiceGrpc;
import pl.krktransit.schedule.contracts.v1.ScheduleVersion;
import pl.krktransit.schedule.contracts.v1.ServiceDay;

public final class FakeScheduleService extends ScheduleServiceGrpc.ScheduleServiceImplBase implements AutoCloseable {
    private static final Metadata.Key<String> ERROR_CODE =
            Metadata.Key.of("schedule-error-code", Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    private static final Context.Key<String> CALLER = Context.key("authorization");
    private static final Instant FIRST_PUBLICATION = Instant.parse("2027-01-01T00:00:00Z");
    private static final Duration RETENTION = Duration.ofHours(24);
    private static final long PATIENCE_SECONDS = 10;

    private final Map<VersionId, Published> versions = new LinkedHashMap<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final List<Fault> faults = new CopyOnWriteArrayList<>();
    private final List<Hold> holds = new CopyOnWriteArrayList<>();
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger mostActive = new AtomicInteger();
    private final AtomicInteger publications = new AtomicInteger();
    private final List<Server> servers = new ArrayList<>();
    private final List<ManagedChannel> channels = new ArrayList<>();
    private UnaryOperator<ListScheduleVersionsResponse> listing = UnaryOperator.identity();
    private UnaryOperator<GetScheduleCatalogResponse> catalogs = UnaryOperator.identity();
    private UnaryOperator<GetLinePatternsResponse> patterns = UnaryOperator.identity();
    private volatile String requiredToken;

    public enum Method { LIST, CATALOG, PATTERNS }

    public record Request(Method method, String feed, String hash, String routeId, List<String> serviceIds,
                          String authorization, Duration timeLeft) {
    }

    private record Fault(Predicate<Request> matching, Status status, String code) {
    }

    private record Published(Instant publishedAt, Instant availableUntil, ProjectionState state, CalendarIssue issue,
                             Map<LocalDate, Integer> days, List<Stop> stops, List<Trip> trips) {
        private Published supersededAt(Instant moment) {
            return new Published(publishedAt, moment.plus(RETENTION), state, issue, days, stops, trips);
        }

        private Published described(ProjectionState next, CalendarIssue reason, Map<LocalDate, Integer> calendar) {
            return new Published(publishedAt, availableUntil, next, reason, calendar, stops, trips);
        }
    }

    public static final class Hold {
        private final Predicate<Request> matching;
        private final Semaphore arrivals = new Semaphore(0);
        private final Semaphore exits = new Semaphore(0);
        private volatile boolean open;

        private Hold(Predicate<Request> matching) {
            this.matching = matching;
        }

        public boolean awaitArrival() {
            return awaitArrival(Duration.ofSeconds(PATIENCE_SECONDS));
        }

        public boolean awaitArrival(Duration patience) {
            return acquire(arrivals, patience);
        }

        public void release() {
            open = true;
            exits.release(Integer.MAX_VALUE / 2);
        }

        private void pass() {
            if (!open) {
                arrivals.release();
                acquire(exits, Duration.ofSeconds(PATIENCE_SECONDS));
            }
        }

        private static boolean acquire(Semaphore semaphore, Duration patience) {
            try {
                return semaphore.tryAcquire(patience.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    public static String routeId(String line) {
        return "route-" + line;
    }

    public static String serviceId(Set<LocalDate> days) {
        return days.stream().sorted().map(LocalDate::toString).collect(Collectors.joining("+", "service-", ""));
    }

    public synchronized FakeScheduleService publish(VersionId version, Timetable timetable) {
        return publish(version, timetable, FIRST_PUBLICATION.plus(Duration.ofHours(publications.get())));
    }

    public synchronized FakeScheduleService publish(VersionId version, Timetable timetable, Instant publishedAt) {
        publications.incrementAndGet();
        versions.replaceAll((id, old) -> id.feed().equals(version.feed()) && old.availableUntil() == null
                ? old.supersededAt(publishedAt) : old);
        List<Stop> stops = timetable.stops().stream().filter(stop -> stop.version().equals(version)).toList();
        List<Trip> trips = timetable.trips().stream().filter(trip -> trip.version().equals(version)).toList();
        Map<LocalDate, Integer> days = new TreeMap<>();
        trips.forEach(trip -> trip.days().forEach(day -> days.merge(day, 1, Integer::sum)));
        versions.put(version, new Published(publishedAt, null, ProjectionState.PROJECTION_STATE_READY, null, days,
                stops, trips));
        return this;
    }

    public synchronized FakeScheduleService calendar(VersionId version, LocalDate... dates) {
        Published old = versions.get(version);
        Map<LocalDate, Integer> days = new TreeMap<>(old.days());
        Arrays.stream(dates).forEach(date -> days.putIfAbsent(date, 0));
        versions.put(version, old.described(old.state(), old.issue(), days));
        return this;
    }

    public synchronized FakeScheduleService notReady(VersionId version) {
        versions.put(version, versions.get(version)
                .described(ProjectionState.PROJECTION_STATE_NOT_READY, null, Map.of()));
        return this;
    }

    public synchronized FakeScheduleService noCalendar(VersionId version, CalendarIssue issue) {
        versions.put(version, versions.get(version)
                .described(ProjectionState.PROJECTION_STATE_NO_CALENDAR, issue, Map.of()));
        return this;
    }

    public synchronized FakeScheduleService remove(VersionId version) {
        versions.remove(version);
        return this;
    }

    public void fail(Predicate<Request> matching, Status status, String code) {
        faults.add(new Fault(matching, status, code));
    }

    public void recover() {
        faults.clear();
    }

    public Hold hold(Predicate<Request> matching) {
        Hold hold = new Hold(matching);
        holds.add(hold);
        return hold;
    }

    public void rewriteListing(UnaryOperator<ListScheduleVersionsResponse> rewrite) {
        listing = rewrite;
    }

    public void rewriteCatalog(UnaryOperator<GetScheduleCatalogResponse> rewrite) {
        catalogs = rewrite;
    }

    public void rewritePatterns(UnaryOperator<GetLinePatternsResponse> rewrite) {
        patterns = rewrite;
    }

    public void requireToken(String token) {
        requiredToken = token;
    }

    public List<Request> requests() {
        return List.copyOf(requests);
    }

    public long count(Method method) {
        return requests.stream().filter(request -> request.method() == method).count();
    }

    public void forgetRequests() {
        requests.clear();
    }

    public int maximumConcurrency() {
        return mostActive.get();
    }

    public ManagedChannel channel() {
        String name = InProcessServerBuilder.generateName();
        try {
            servers.add(InProcessServerBuilder.forName(name).addService(intercepted()).build().start());
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
        ManagedChannel channel = InProcessChannelBuilder.forName(name).build();
        channels.add(channel);
        return channel;
    }

    public int listen() {
        try {
            Server server = NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", 0))
                    .addService(intercepted()).build().start();
            servers.add(server);
            return server.getPort();
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public void close() {
        holds.forEach(Hold::release);
        channels.forEach(ManagedChannel::shutdownNow);
        servers.forEach(Server::shutdownNow);
    }

    @Override
    public void listScheduleVersions(ListScheduleVersionsRequest request,
                                     StreamObserver<ListScheduleVersionsResponse> observer) {
        answer(observer, received(Method.LIST, "", "", "", List.of()), () -> listing.apply(listed()));
    }

    @Override
    public void getScheduleCatalog(GetScheduleCatalogRequest request,
                                   StreamObserver<GetScheduleCatalogResponse> observer) {
        Request received = received(Method.CATALOG, name(request.getFeedId()), request.getHash(), "", List.of());
        answer(observer, received, () -> catalogs.apply(catalog(published(received), request.getHash())));
    }

    @Override
    public void getLinePatterns(GetLinePatternsRequest request, StreamObserver<GetLinePatternsResponse> observer) {
        Request received = received(Method.PATTERNS, name(request.getFeedId()), request.getHash(),
                request.getRouteId(), List.copyOf(request.getServiceIdsList()));
        answer(observer, received, () -> patterns.apply(linePatterns(published(received), received)));
    }

    private ServerServiceDefinition intercepted() {
        return ServerInterceptors.intercept(this, new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call,
                    Metadata headers, ServerCallHandler<ReqT, RespT> next) {
                String authorization = Objects.requireNonNullElse(headers.get(AUTHORIZATION), "");
                if (requiredToken != null && !authorization.equals("Bearer " + requiredToken)) {
                    call.close(Status.UNAUTHENTICATED, new Metadata());
                    return new ServerCall.Listener<>() {
                    };
                }
                return Contexts.interceptCall(Context.current().withValue(CALLER, authorization), call, headers, next);
            }
        });
    }

    private Request received(Method method, String feed, String hash, String routeId, List<String> serviceIds) {
        Duration timeLeft = Optional.ofNullable(Context.current().getDeadline())
                .map(deadline -> Duration.ofNanos(deadline.timeRemaining(TimeUnit.NANOSECONDS))).orElse(null);
        Request request = new Request(method, feed, hash, routeId, serviceIds, CALLER.get(), timeLeft);
        requests.add(request);
        return request;
    }

    private <T> void answer(StreamObserver<T> observer, Request request, Supplier<T> response) {
        mostActive.accumulateAndGet(active.incrementAndGet(), Math::max);
        T value = null;
        RuntimeException refusal;
        try {
            holds.stream().filter(hold -> hold.matching.test(request)).forEach(Hold::pass);
            refusal = faults.stream().filter(fault -> fault.matching().test(request)).findFirst()
                    .map(fault -> refusal(fault.status(), fault.code())).orElse(null);
            if (refusal == null) {
                value = response.get();
            }
        } catch (StatusRuntimeException missing) {
            refusal = missing;
        } finally {
            active.decrementAndGet();
        }
        if (refusal != null) {
            observer.onError(refusal);
            return;
        }
        observer.onNext(value);
        observer.onCompleted();
    }

    private static StatusRuntimeException refusal(Status status, String code) {
        Metadata trailers = new Metadata();
        if (code != null) {
            trailers.put(ERROR_CODE, code);
        }
        return status.asRuntimeException(trailers);
    }

    private synchronized Published published(Request request) {
        return versions.entrySet().stream()
                .filter(entry -> entry.getKey().feed().name().equals(request.feed())
                        && entry.getKey().hash().equals(request.hash()))
                .map(Map.Entry::getValue).findFirst()
                .orElseThrow(() -> refusal(Status.FAILED_PRECONDITION, "VERSION_UNAVAILABLE"));
    }

    private synchronized ListScheduleVersionsResponse listed() {
        return ListScheduleVersionsResponse.newBuilder().addAllVersions(versions.entrySet().stream()
                .map(entry -> version(entry.getKey(), entry.getValue())).toList()).build();
    }

    private static ScheduleVersion version(VersionId id, Published source) {
        var version = ScheduleVersion.newBuilder()
                .setFeedId(FeedId.newBuilder().setCityId(id.feed().cityId()).setSourceId(id.feed().sourceId()))
                .setHash(id.hash()).setPublishedAt(timestamp(source.publishedAt())).setProjectionFormat(1)
                .setState(source.state())
                .addAllDays(source.days().entrySet().stream().map(day -> ServiceDay.newBuilder()
                        .setDate(day.getKey().toString()).setTripsCount(day.getValue()).build()).toList());
        if (source.availableUntil() != null) {
            version.setAvailableUntil(timestamp(source.availableUntil()));
        }
        if (source.issue() != null) {
            version.setCalendarIssue(source.issue());
        }
        return version.build();
    }

    private static Timestamp timestamp(Instant instant) {
        return Timestamp.newBuilder().setSeconds(instant.getEpochSecond()).setNanos(instant.getNano()).build();
    }

    private static String name(FeedId feed) {
        return feed.getCityId() + ":" + feed.getSourceId();
    }

    private static GetScheduleCatalogResponse catalog(Published source, String hash) {
        var lines = new TreeSet<>(source.trips().stream().map(Trip::line).toList());
        var services = new TreeMap<String, Set<LocalDate>>();
        source.trips().forEach(trip -> services.put(serviceId(trip.days()), trip.days()));
        return GetScheduleCatalogResponse.newBuilder().setHash(hash)
                .addAllLines(lines.stream()
                        .map(line -> CatalogLine.newBuilder().setRouteId(routeId(line)).setLineNumber(line).build())
                        .toList())
                .addAllStops(source.stops().stream().map(FakeScheduleService::stop).toList())
                .addAllServices(services.entrySet().stream().map(service -> CatalogService.newBuilder()
                        .setServiceId(service.getKey())
                        .addAllDates(service.getValue().stream().sorted().map(LocalDate::toString).toList())
                        .build()).toList())
                .build();
    }

    private static CatalogStop stop(Stop source) {
        var stop = CatalogStop.newBuilder().setStopId(source.stopId()).setStopName(source.name());
        source.code().ifPresent(stop::setStopCode);
        source.description().ifPresent(stop::setStopDesc);
        source.point().ifPresent(point -> stop.setLatitude(point.latitude()).setLongitude(point.longitude()));
        return stop.build();
    }

    private static GetLinePatternsResponse linePatterns(Published source, Request request) {
        Map<List<Object>, List<Trip>> groups = source.trips().stream()
                .filter(trip -> routeId(trip.line()).equals(request.routeId()))
                .filter(trip -> request.serviceIds().isEmpty()
                        || request.serviceIds().contains(serviceId(trip.days())))
                .collect(Collectors.groupingBy(FakeScheduleService::shape, LinkedHashMap::new, Collectors.toList()));
        return GetLinePatternsResponse.newBuilder().setHash(request.hash()).setRouteId(request.routeId())
                .addAllPatterns(groups.values().stream().map(FakeScheduleService::pattern).toList()).build();
    }

    private static List<Object> shape(Trip trip) {
        return List.of(trip.visits(), trip.headsign(), trip.shapeId());
    }

    private static LinePattern pattern(List<Trip> trips) {
        Trip first = trips.getFirst();
        var pattern = LinePattern.newBuilder()
                .addAllStops(first.visits().stream().map(FakeScheduleService::patternStop).toList())
                .addAllTrips(trips.stream().map(FakeScheduleService::patternTrip).toList());
        first.headsign().ifPresent(pattern::setHeadsign);
        first.shapeId().ifPresent(pattern::setShapeId);
        return pattern.build();
    }

    private static PatternStop patternStop(StopVisit visit) {
        return PatternStop.newBuilder().setStopSequence(visit.stopSequence()).setStopId(visit.stop().stopId())
                .setPickupType(type(visit.boarding())).setDropOffType(type(visit.alighting())).build();
    }

    private static int type(BoardingRule rule) {
        return switch (rule) {
            case ALLOWED -> 0;
            case FORBIDDEN -> 1;
            case ON_REQUEST -> 3;
        };
    }

    private static PatternTrip patternTrip(Trip trip) {
        List<Integer> arrivals = IntStream.range(0, trip.times().calls()).map(trip.times()::arrival).boxed().toList();
        List<Integer> departures = IntStream.range(0, trip.times().calls()).map(trip.times()::departure).boxed()
                .toList();
        return PatternTrip.newBuilder().setTripId(trip.id().value()).setServiceId(serviceId(trip.days()))
                .addAllArrivalSeconds(arrivals)
                .addAllDepartureSeconds(departures.equals(arrivals) ? List.of() : departures).build();
    }
}
