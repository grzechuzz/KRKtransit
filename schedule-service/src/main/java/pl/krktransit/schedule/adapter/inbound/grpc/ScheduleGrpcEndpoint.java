package pl.krktransit.schedule.adapter.inbound.grpc;

import io.grpc.Context;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.krktransit.schedule.application.importing.ImportFailure;
import pl.krktransit.schedule.application.querying.LookupFailure;
import pl.krktransit.schedule.application.querying.QueryCancellation;
import pl.krktransit.schedule.application.querying.QueryCancelled;
import pl.krktransit.schedule.application.querying.ScheduleQueries;
import pl.krktransit.schedule.contracts.v1.GetCurrentHashRequest;
import pl.krktransit.schedule.contracts.v1.GetCurrentHashResponse;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsRequest;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsResponse;
import pl.krktransit.schedule.contracts.v1.GetLineRoutesRequest;
import pl.krktransit.schedule.contracts.v1.GetLineRoutesResponse;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogRequest;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogResponse;
import pl.krktransit.schedule.contracts.v1.GetShapeRequest;
import pl.krktransit.schedule.contracts.v1.GetShapeResponse;
import pl.krktransit.schedule.contracts.v1.GetTripContextRequest;
import pl.krktransit.schedule.contracts.v1.GetTripContextResponse;
import pl.krktransit.schedule.contracts.v1.ListScheduleVersionsRequest;
import pl.krktransit.schedule.contracts.v1.ListScheduleVersionsResponse;
import pl.krktransit.schedule.contracts.v1.ScheduleServiceGrpc;
import pl.krktransit.schedule.domain.feed.FeedId;

public final class ScheduleGrpcEndpoint extends ScheduleServiceGrpc.ScheduleServiceImplBase {
    private static final Logger LOG = LoggerFactory.getLogger(ScheduleGrpcEndpoint.class);
    private static final Pattern UNPRINTABLE = Pattern.compile("[\\p{C}\\p{Zl}\\p{Zp}]");
    private final ScheduleQueries queries;
    private final GrpcResponseMapper responses = new GrpcResponseMapper();
    private final GrpcFailureMapper failures = new GrpcFailureMapper();
    private final ProjectionResponseMapper projections = new ProjectionResponseMapper();
    private final ResponseSizeLimit sizeLimit = new ResponseSizeLimit(failures);

    public ScheduleGrpcEndpoint(ScheduleQueries queries) {
        this.queries = queries;
    }

    @Override
    public void getCurrentHash(GetCurrentHashRequest request, StreamObserver<GetCurrentHashResponse> observer) {
        respond("GetCurrentHash", observer, () -> GetCurrentHashResponse.newBuilder()
                .setHash(queries.getCurrentHash(feedId(request.hasFeedId(), request.getFeedId())).value()).build());
    }

    @Override
    public void getTripContext(GetTripContextRequest request, StreamObserver<GetTripContextResponse> observer) {
        respond("GetTripContext", observer, () -> responses.trip(queries.getTripContext(request.getHash(), request.getTripId())));
    }

    @Override
    public void getShape(GetShapeRequest request, StreamObserver<GetShapeResponse> observer) {
        respond("GetShape", observer, () -> responses.shape(queries.getShape(request.getHash(), request.getShapeId())));
    }

    @Override
    public void getLineRoutes(GetLineRoutesRequest request,
                              StreamObserver<GetLineRoutesResponse> observer) {
        respond("GetLineRoutes", observer, () -> responses.lineRoutes(queries.getLineRoutes(request.getLineNumber())));
    }

    @Override
    public void listScheduleVersions(ListScheduleVersionsRequest request,
                                     StreamObserver<ListScheduleVersionsResponse> observer) {
        respondUnlessCancelled("ListScheduleVersions", observer, cancellation -> sizeLimit.enforce(
                () -> "operation=ListScheduleVersions",
                () -> projections.versions(queries.listVersions(cancellation))));
    }

    @Override
    public void getScheduleCatalog(GetScheduleCatalogRequest request,
                                   StreamObserver<GetScheduleCatalogResponse> observer) {
        respondUnlessCancelled("GetScheduleCatalog", observer, cancellation -> {
            var feed = feedId(request.hasFeedId(), request.getFeedId());
            return sizeLimit.enforce(
                    () -> "operation=GetScheduleCatalog feed=" + feed + " hash=" + request.getHash(),
                    () -> projections.catalog(queries.getCatalog(feed, request.getHash(), cancellation)));
        });
    }

    @Override
    public void getLinePatterns(GetLinePatternsRequest request,
                                StreamObserver<GetLinePatternsResponse> observer) {
        respondUnlessCancelled("GetLinePatterns", observer, cancellation -> {
            var feed = feedId(request.hasFeedId(), request.getFeedId());
            return sizeLimit.enforce(
                    () -> "operation=GetLinePatterns feed=" + feed + " hash=" + request.getHash()
                            + " route_id=" + printable(request.getRouteId()),
                    () -> projections.linePatterns(request.getHash(), request.getRouteId(), queries.getLinePatterns(
                            feed, request.getHash(), request.getRouteId(), request.getServiceIdsList(),
                            cancellation)));
        });
    }

    private static String printable(String value) {
        return UNPRINTABLE.matcher(value).replaceAll("?");
    }

    private FeedId feedId(boolean present, pl.krktransit.schedule.contracts.v1.FeedId feed) {
        if (!present) throw new IllegalArgumentException("feed_id is required");
        return new FeedId(feed.getCityId(), feed.getSourceId());
    }

    private <T> void respondUnlessCancelled(String operation, StreamObserver<T> observer,
                                            Function<QueryCancellation, T> action) {
        var context = Context.current();
        var cancellation = new QueryCancellation();
        Context.CancellationListener listener = ignored -> cancellation.cancel();
        context.addListener(listener, Runnable::run);
        try {
            respond(operation, observer, () -> action.apply(cancellation));
        } finally {
            context.removeListener(listener);
        }
    }

    private <T> void respond(String operation, StreamObserver<T> observer, Supplier<T> action) {
        T response;
        try {
            response = action.get();
        } catch (IllegalArgumentException failure) {
            observer.onError(failures.invalidArgument(failure));
            return;
        } catch (LookupFailure failure) {
            observer.onError(failures.lookup(failure));
            return;
        } catch (QueryCancelled cancelled) {
            observer.onError(Status.CANCELLED.withDescription(cancelled.getMessage()).asRuntimeException());
            return;
        } catch (StatusRuntimeException refusal) {
            observer.onError(refusal);
            return;
        } catch (ImportFailure failure) {
            var error = failures.storage(failure);
            LOG.error("Schedule storage read failed: operation={}", operation, failure);
            observer.onError(error);
            return;
        }
        observer.onNext(response);
        observer.onCompleted();
    }
}
