package pl.krktransit.schedule.adapter.outbound.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import okio.Buffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import pl.krktransit.schedule.adapter.outbound.archive.ContentAddressedArchiveStore;
import pl.krktransit.schedule.application.importing.ImportFailure;
import pl.krktransit.schedule.application.importing.ImportFeed;
import pl.krktransit.schedule.application.port.FeedParser;
import pl.krktransit.schedule.application.port.SchedulePublication;
import pl.krktransit.schedule.domain.feed.FeedConfig;
import pl.krktransit.schedule.domain.feed.FeedId;

@Timeout(20)
class UnusableFeedArchiveTest {
    private static final int ATTEMPTS = 3;
    @TempDir Path temporary;
    @TempDir Path archives;
    private MockWebServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = new MockWebServer();
        server.start();
    }

    @AfterEach
    void stopServer() throws IOException { server.close(); }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unusableBodies")
    void retriesASuccessfulResponseWithoutAUsableZip(String name, byte[] body) throws IOException {
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) enqueue(body);

        try (var downloader = downloader()) {
            assertThatThrownBy(() -> downloader.download(feed()))
                    .isInstanceOfSatisfying(ImportFailure.class, failure ->
                            assertThat(failure.kind()).isEqualTo(ImportFailure.Kind.DOWNLOAD));
            assertThat(server.getRequestCount()).isEqualTo(ATTEMPTS);
            assertThat(zipFiles(temporary)).isEmpty();
        }
    }

    @Test
    void acceptsAUsableZipAfterAnEmptyResponse() throws IOException {
        byte[] usable = zipWithOneEntry();
        enqueue(new byte[0]);
        enqueue(usable);

        try (var downloader = downloader()) {
            assertThat(downloader.download(feed()).path()).hasBinaryContent(usable);
            assertThat(server.getRequestCount()).isEqualTo(2);
        }
    }

    @Test
    void neverArchivesAnEmptyResponse() throws IOException {
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) enqueue(new byte[0]);
        var importer = new ImportFeed(mock(SchedulePublication.class),
                new ContentAddressedArchiveStore(archives), mock(FeedParser.class));

        try (var downloader = downloader()) {
            try {
                importer.execute(feed(), downloader.download(feed()));
            } catch (ImportFailure expected) {
                assertThat(expected.kind()).isEqualTo(ImportFailure.Kind.DOWNLOAD);
            }
        }

        assertThat(zipFiles(archives)).isEmpty();
    }

    private static Stream<Arguments> unusableBodies() throws IOException {
        byte[] usable = zipWithOneEntry();
        return Stream.of(
                Arguments.of("empty body", new byte[0]),
                Arguments.of("HTML page", "<html>maintenance</html>".getBytes(StandardCharsets.UTF_8)),
                Arguments.of("truncated ZIP", Arrays.copyOf(usable, usable.length / 2)),
                Arguments.of("ZIP without entries", zip()));
    }

    private static byte[] zipWithOneEntry() throws IOException { return zip("routes.txt"); }

    private static byte[] zip(String... names) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write("route_id\n1\n".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static List<Path> zipFiles(Path directory) throws IOException {
        try (var files = Files.walk(directory)) {
            return files.filter(path -> path.getFileName().toString().endsWith(".zip")).toList();
        }
    }

    private void enqueue(byte[] body) {
        server.enqueue(new MockResponse.Builder().body(new Buffer().write(body)).build());
    }

    private FeedConfig feed() {
        return new FeedConfig(new FeedId("krakow", "test"), server.url("/feed.zip").uri());
    }

    private HttpFeedDownloader downloader() {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).version(HttpClient.Version.HTTP_1_1).build();
        return new HttpFeedDownloader(client, temporary, Duration.ofSeconds(5), ATTEMPTS, Duration.ZERO,
                Duration.ofSeconds(2), 1024 * 1024);
    }
}
