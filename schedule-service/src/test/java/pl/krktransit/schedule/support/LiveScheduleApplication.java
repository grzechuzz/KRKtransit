package pl.krktransit.schedule.support;

import com.sun.net.httpserver.HttpServer;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.stub.MetadataUtils;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.grpc.server.lifecycle.GrpcServerLifecycle;
import pl.krktransit.schedule.bootstrap.ScheduleApplication;
import pl.krktransit.schedule.contracts.v1.ScheduleServiceGrpc;

public record LiveScheduleApplication(String databaseUrl, String databaseUser, String databasePassword, Path directory) {
    public static final List<String> SOURCES = List.of("mpk", "mobilis", "tram");
    private static final String TOKEN = "disposable-service-token";

    public ConfigurableApplicationContext start(FixtureProvider provider, boolean jobsEnabled) {
        var arguments = new ArrayList<>(List.of(
                "--spring.datasource.url=" + databaseUrl,
                "--spring.datasource.username=" + databaseUser,
                "--spring.datasource.password=" + databasePassword,
                "--spring.grpc.server.address=127.0.0.1", "--spring.grpc.server.port=0",
                "--schedule.jobs-enabled=" + jobsEnabled, "--schedule.grpc-token=" + TOKEN,
                "--schedule.download.attempts=1",
                "--schedule.archive-directory=" + directory.resolve("archives"),
                "--schedule.temp-directory=" + directory.resolve("downloads")));
        for (int index = 0; index < SOURCES.size(); index++) {
            String prefix = "--schedule.feeds[" + index + "].";
            arguments.add(prefix + "city-id=krakow");
            arguments.add(prefix + "source-id=" + SOURCES.get(index));
            arguments.add(prefix + "static-url=" + provider.url(SOURCES.get(index)));
        }
        return new SpringApplicationBuilder(ScheduleApplication.class).web(WebApplicationType.NONE)
                .run(arguments.toArray(String[]::new));
    }

    public static final class LiveClient implements AutoCloseable {
        private final ManagedChannel channel;
        private final ScheduleServiceGrpc.ScheduleServiceBlockingStub stub;

        public LiveClient(ConfigurableApplicationContext application) {
            int port = application.getBean(GrpcServerLifecycle.class).getPort();
            channel = ManagedChannelBuilder.forAddress("127.0.0.1", port).usePlaintext().build();
            var headers = new Metadata();
            headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + TOKEN);
            stub = ScheduleServiceGrpc.newBlockingStub(channel)
                    .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
        }

        public ScheduleServiceGrpc.ScheduleServiceBlockingStub stub() {
            return stub.withDeadlineAfter(5, TimeUnit.SECONDS);
        }

        public ScheduleServiceGrpc.ScheduleServiceBlockingStub anonymous() {
            return ScheduleServiceGrpc.newBlockingStub(channel).withDeadlineAfter(5, TimeUnit.SECONDS);
        }

        @Override
        public void close() throws InterruptedException { channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS); }
    }

    public static final class FixtureProvider implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        private final ConcurrentHashMap<String, byte[]> content = new ConcurrentHashMap<>();

        public FixtureProvider(byte[] first) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            for (String source : SOURCES) {
                content.put(source, first);
                server.createContext("/" + source, exchange -> {
                    try (exchange) {
                        byte[] response = content.get(source);
                        exchange.sendResponseHeaders(200, response.length);
                        exchange.getResponseBody().write(response);
                    }
                });
            }
            server.setExecutor(executor);
            server.start();
        }

        public void set(String source, byte[] zip) { content.put(source, zip); }

        private String url(String source) { return "http://127.0.0.1:" + server.getAddress().getPort() + "/" + source; }

        @Override
        public void close() { server.stop(0); executor.shutdownNow(); }
    }
}
