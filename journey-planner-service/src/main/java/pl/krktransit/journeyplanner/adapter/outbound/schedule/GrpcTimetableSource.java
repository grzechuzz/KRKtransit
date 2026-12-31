package pl.krktransit.journeyplanner.adapter.outbound.schedule;

import io.grpc.Channel;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import pl.krktransit.journeyplanner.application.port.LineTrips;
import pl.krktransit.journeyplanner.application.port.ListedVersion;
import pl.krktransit.journeyplanner.application.port.SourceFailure;
import pl.krktransit.journeyplanner.application.port.TimetableSource;
import pl.krktransit.journeyplanner.application.port.VersionCatalog;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.schedule.contracts.v1.FeedId;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsRequest;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsResponse;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogRequest;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogResponse;
import pl.krktransit.schedule.contracts.v1.ListScheduleVersionsRequest;
import pl.krktransit.schedule.contracts.v1.ScheduleServiceGrpc;

public final class GrpcTimetableSource implements TimetableSource {
    private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    private static final Duration LIST_DEADLINE = Duration.ofSeconds(5);
    private static final Duration READ_DEADLINE = Duration.ofSeconds(10);
    private static final int MAXIMUM_REPLY_BYTES = 8 * 1024 * 1024;

    private final ScheduleServiceGrpc.ScheduleServiceBlockingStub stub;
    private final ReentrantLock oneCall = new ReentrantLock();
    private final ScheduleRefusals refusals = new ScheduleRefusals();
    private final VersionListMapper versionLists = new VersionListMapper();
    private final CatalogMapper catalogs = new CatalogMapper();
    private final LinePatternMapper patterns = new LinePatternMapper();

    public GrpcTimetableSource(Channel channel, String token) {
        var headers = new Metadata();
        if (token != null && !token.isBlank()) {
            headers.put(AUTHORIZATION, "Bearer " + token);
        }
        this.stub = ScheduleServiceGrpc.newBlockingStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                .withMaxInboundMessageSize(MAXIMUM_REPLY_BYTES);
    }

    @Override
    public List<ListedVersion> versions() {
        var request = ListScheduleVersionsRequest.getDefaultInstance();
        var response = exchange(LIST_DEADLINE, call -> call.listScheduleVersions(request),
                failure -> refusals.translate(failure, SourceFailure::ofListing));
        return mapped(() -> versionLists.map(response),
                () -> refusals.invalidReply(SourceFailure::ofListing));
    }

    @Override
    public VersionCatalog catalog(VersionId version) {
        BiFunction<SourceFailure.Kind, String, SourceFailure> failureOf =
                (kind, code) -> SourceFailure.ofCatalog(kind, version, code);
        var request = GetScheduleCatalogRequest.newBuilder().setFeedId(feed(version)).setHash(version.hash())
                .build();
        GetScheduleCatalogResponse response = exchange(READ_DEADLINE, call -> call.getScheduleCatalog(request),
                failure -> refusals.translate(failure, failureOf));
        if (!response.getHash().equals(version.hash())) {
            throw refusals.invalidReply(failureOf);
        }
        return mapped(() -> catalogs.map(response, version), () -> refusals.invalidReply(failureOf));
    }

    @Override
    public LineTrips lineTrips(VersionCatalog catalog, VersionCatalog.Line line,
                               Map<String, Set<LocalDate>> serviceDays) {
        Map<String, Set<LocalDate>> running = running(serviceDays);
        if (running.isEmpty()) {
            return new LineTrips(Map.of(), 0);
        }
        VersionId version = catalog.version();
        BiFunction<SourceFailure.Kind, String, SourceFailure> failureOf =
                (kind, code) -> SourceFailure.ofLine(kind, version, line.routeId(), code);
        var request = GetLinePatternsRequest.newBuilder().setFeedId(feed(version)).setHash(version.hash())
                .setRouteId(line.routeId()).addAllServiceIds(new TreeSet<>(running.keySet())).build();
        GetLinePatternsResponse response = exchange(READ_DEADLINE, call -> call.getLinePatterns(request),
                failure -> refusals.translate(failure, failureOf));
        if (!answers(response, request)) {
            throw refusals.invalidReply(failureOf);
        }
        return mapped(() -> patterns.map(response, catalog, line, running), () -> refusals.invalidReply(failureOf));
    }

    private static boolean answers(GetLinePatternsResponse response, GetLinePatternsRequest request) {
        return response.getHash().equals(request.getHash()) && response.getRouteId().equals(request.getRouteId());
    }

    private static Map<String, Set<LocalDate>> running(Map<String, Set<LocalDate>> serviceDays) {
        Map<String, Set<LocalDate>> running = new LinkedHashMap<>();
        serviceDays.forEach((serviceId, days) -> {
            if (!days.isEmpty()) {
                running.put(serviceId, days);
            }
        });
        return running;
    }

    private static FeedId feed(VersionId version) {
        return FeedId.newBuilder().setCityId(version.feed().cityId()).setSourceId(version.feed().sourceId()).build();
    }

    private <T> T exchange(Duration deadline, Function<ScheduleServiceGrpc.ScheduleServiceBlockingStub, T> read,
                           Function<StatusRuntimeException, SourceFailure> refused) {
        oneCall.lock();
        try {
            return read.apply(stub.withDeadlineAfter(deadline.toNanos(), TimeUnit.NANOSECONDS));
        } catch (StatusRuntimeException failure) {
            throw refused.apply(failure);
        } finally {
            oneCall.unlock();
        }
    }

    private static <T> T mapped(Supplier<T> mapping, Supplier<SourceFailure> invalid) {
        try {
            return mapping.get();
        } catch (IllegalArgumentException | DateTimeException failure) {
            throw invalid.get();
        }
    }
}
