package pl.krktransit.schedule.adapter.inbound.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.NettyServerBuilder;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import pl.krktransit.schedule.application.port.ScheduleReader;
import pl.krktransit.schedule.application.querying.QueryCancellation;
import pl.krktransit.schedule.application.querying.ResponseTooLarge;
import pl.krktransit.schedule.application.querying.ScheduleCatalog;
import pl.krktransit.schedule.application.querying.ScheduleQueries;
import pl.krktransit.schedule.application.querying.ScheduleVersionSummary;
import pl.krktransit.schedule.application.querying.ShapeContext;
import pl.krktransit.schedule.application.querying.TripContext;
import pl.krktransit.schedule.contracts.v1.FeedId;
import pl.krktransit.schedule.contracts.v1.GetLinePatternsRequest;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogRequest;
import pl.krktransit.schedule.contracts.v1.GetScheduleCatalogResponse;
import pl.krktransit.schedule.contracts.v1.ScheduleServiceGrpc;
import pl.krktransit.schedule.domain.linepattern.LinePattern;
import pl.krktransit.schedule.domain.lineroute.RouteVariant;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;
import pl.krktransit.schedule.domain.schedule.Stop;

@Timeout(30)
@ExtendWith(OutputCaptureExtension.class)
class GrpcResponseLimitComponentTest {
    private static final String HASH = "a".repeat(64);
    private static final int FOUR_MEBIBYTES = 4_194_304;
    private static final int PROBE_LENGTH = 4_000_000;

    private final LargeReader reader = new LargeReader();
    private Server server;
    private ManagedChannel channel;
    private ScheduleServiceGrpc.ScheduleServiceBlockingStub client;

    @BeforeEach
    void startServer() throws IOException {
        var loopback = InetAddress.getLoopbackAddress();
        server = NettyServerBuilder.forAddress(new InetSocketAddress(loopback, 0))
                .addService(new ScheduleGrpcEndpoint(new ScheduleQueries(reader))).build().start();
        channel = ManagedChannelBuilder.forAddress(loopback.getHostAddress(), server.getPort()).usePlaintext().build();
        client = ScheduleServiceGrpc.newBlockingStub(channel).withDeadlineAfter(20, TimeUnit.SECONDS);
    }

    @AfterEach
    void stopServer() throws InterruptedException {
        channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    @Test
    void clientWithDefaultLimitReceivesExactlyFourMebibytes() {
        reader.descriptionLength = lengthGivingExactlyFourMebibytes();

        assertThat(catalog().getSerializedSize()).isEqualTo(FOUR_MEBIBYTES);
    }

    @Test
    void oneByteMoreGivesResponseTooLargeOnce(CapturedOutput output) {
        reader.descriptionLength = lengthGivingExactlyFourMebibytes() + 1;
        reader.reads.set(0);

        var failure = assertThrows(StatusRuntimeException.class, this::catalog);

        assertRefusal(failure);
        assertThat(reader.reads).hasValue(1);
        assertThat(output.getAll().lines().filter(line -> line.contains("Schedule response refused")))
                .singleElement().asString()
                .contains("operation=GetScheduleCatalog", "feed=krakow:mpk", "hash=" + HASH, " size_bytes=4194305")
                .doesNotContain("minimum_size_bytes");
    }

    @Test
    void refusalIsOneLogLineEvenForAHostileRouteId(CapturedOutput output) {
        var request = GetLinePatternsRequest.newBuilder().setFeedId(feed()).setHash(HASH)
                .setRouteId("line\nforged\r\u2028\u2029\u0085\u001b[31m end").build();

        var failure = assertThrows(StatusRuntimeException.class, () -> client.getLinePatterns(request));

        assertRefusal(failure);
        assertThat(output.getAll().lines().filter(line -> line.contains("forged"))).singleElement().asString()
                .contains("Schedule response refused", "operation=GetLinePatterns", "feed=krakow:mpk",
                        "hash=" + HASH, "minimum_size_bytes=5000000", "route_id=line?forged?????[31m end")
                .doesNotContain("\u001b[31m", "\u2028", "\u2029", "\u0085");
    }

    private static void assertRefusal(StatusRuntimeException failure) {
        assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.RESOURCE_EXHAUSTED);
        assertThat(failure.getTrailers().get(Metadata.Key.of("schedule-error-code", Metadata.ASCII_STRING_MARSHALLER)))
                .isEqualTo("RESPONSE_TOO_LARGE");
        assertThat(failure.getStatus().getDescription()).contains("same request will fail again")
                .doesNotContain("forged", HASH);
    }

    private int lengthGivingExactlyFourMebibytes() {
        reader.descriptionLength = PROBE_LENGTH;
        return PROBE_LENGTH + FOUR_MEBIBYTES - catalog().getSerializedSize();
    }

    private GetScheduleCatalogResponse catalog() {
        return client.getScheduleCatalog(GetScheduleCatalogRequest.newBuilder().setFeedId(feed()).setHash(HASH).build());
    }

    private static FeedId feed() {
        return FeedId.newBuilder().setCityId("krakow").setSourceId("mpk").build();
    }

    private static final class LargeReader implements ScheduleReader {
        private final AtomicInteger reads = new AtomicInteger();
        private volatile int descriptionLength;

        @Override
        public ScheduleCatalog catalog(pl.krktransit.schedule.domain.feed.FeedId feed, ScheduleHash hash,
                                       QueryCancellation cancellation) {
            reads.incrementAndGet();
            var stop = new Stop("stop", "Stop", null, "x".repeat(descriptionLength), null, null);
            return new ScheduleCatalog(hash, List.of(), List.of(stop), List.of());
        }

        @Override
        public List<LinePattern> linePatterns(pl.krktransit.schedule.domain.feed.FeedId feed, ScheduleHash hash,
                                              String routeId, List<String> serviceIds,
                                              QueryCancellation cancellation) {
            throw new ResponseTooLarge(5_000_000);
        }

        @Override
        public ScheduleHash currentHash(pl.krktransit.schedule.domain.feed.FeedId feed) {
            throw new AssertionError();
        }

        @Override
        public TripContext tripContext(ScheduleHash hash, String tripId) {
            throw new AssertionError();
        }

        @Override
        public ShapeContext shape(ScheduleHash hash, String shapeId) {
            throw new AssertionError();
        }

        @Override
        public List<RouteVariant> lineRouteVariants(String lineNumber) {
            throw new AssertionError();
        }

        @Override
        public List<ScheduleVersionSummary> availableVersions(QueryCancellation cancellation) {
            throw new AssertionError();
        }
    }
}
