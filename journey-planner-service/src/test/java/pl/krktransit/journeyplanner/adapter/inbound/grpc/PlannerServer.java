package pl.krktransit.journeyplanner.adapter.inbound.grpc;

import com.google.protobuf.Timestamp;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.MetadataUtils;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import pl.krktransit.journeyplanner.application.search.SearchBudget;
import pl.krktransit.journeyplanner.application.search.SearchPool;
import pl.krktransit.journeyplanner.application.search.SearchRequest;
import pl.krktransit.journeyplanner.application.search.SearchResult;
import pl.krktransit.journeyplanner.contracts.v1.Endpoint;
import pl.krktransit.journeyplanner.contracts.v1.JourneyPlannerServiceGrpc;
import pl.krktransit.journeyplanner.contracts.v1.SearchJourneysRequest;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;
import pl.krktransit.journeyplanner.support.MutableClock;

final class PlannerServer implements AutoCloseable {
    static final String TOKEN = "planner-test-token";

    final SearchPool pool;
    private final Server server;
    private final ManagedChannel channel;

    PlannerServer(BiFunction<SearchRequest, SearchBudget, SearchResult> search, ServerInterceptor... around) {
        pool = new SearchPool(search, new MutableClock(Instant.parse("2027-01-12T11:00:00Z")));
        String name = InProcessServerBuilder.generateName();
        try {
            server = InProcessServerBuilder.forName(name).addService(ServerInterceptors.intercept(
                    ServerInterceptors.intercept(new JourneyPlannerGrpcEndpoint(pool, TransferPolicy.STANDARD), around),
                    new BearerTokenInterceptor(TOKEN))).build().start();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        channel = InProcessChannelBuilder.forName(name).build();
    }

    JourneyPlannerServiceGrpc.JourneyPlannerServiceBlockingStub anonymous() {
        return JourneyPlannerServiceGrpc.newBlockingStub(channel).withDeadlineAfter(20, TimeUnit.SECONDS);
    }

    JourneyPlannerServiceGrpc.JourneyPlannerServiceBlockingStub client() {
        return anonymous().withInterceptors(MetadataUtils.newAttachHeadersInterceptor(authorization(TOKEN)));
    }

    JourneyPlannerServiceGrpc.JourneyPlannerServiceFutureStub futureClient() {
        return JourneyPlannerServiceGrpc.newFutureStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(authorization(TOKEN)));
    }

    static Metadata authorization(String token) {
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + token);
        return headers;
    }

    static SearchJourneysRequest request() {
        return SearchJourneysRequest.newBuilder().setOrigin(Endpoint.newBuilder().setStopCode("A"))
                .setDestination(Endpoint.newBuilder().setStopCode("B"))
                .setTime(Timestamp.newBuilder().setSeconds(1_800_000_000)).build();
    }

    @Override
    public void close() {
        channel.shutdownNow();
        server.shutdownNow();
        pool.close();
    }
}
