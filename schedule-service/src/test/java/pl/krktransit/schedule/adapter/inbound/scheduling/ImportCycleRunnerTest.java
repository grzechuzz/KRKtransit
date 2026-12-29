package pl.krktransit.schedule.adapter.inbound.scheduling;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import pl.krktransit.schedule.application.importing.*;
import pl.krktransit.schedule.application.port.*;
import pl.krktransit.schedule.domain.feed.*;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;

import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.text.MessageFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ImportCycleRunnerTest {
    @TempDir Path temporary;
    private final ScheduleHash hash = new ScheduleHash("a".repeat(64));
    private final List<FeedConfig> feeds = List.of(feed("mpk"), feed("mobilis"), feed("tram"));

    @Test
    void allDownloadsStartBeforeAwaitingAndEachCycleUsesFreshTasks() throws IOException {
        var arrivals = new CountDownLatch(3);
        var calls = new AtomicInteger();
        var store = new FakePublication();
        FeedDownloader downloader = config -> {
            calls.incrementAndGet();
            arrivals.countDown();
            await(arrivals);
            return downloaded(config);
        };
        var importer = new ImportFeed(store, new FakeArchive(), (id, zip, sink) -> {});
        try (var runner = new ImportCycleRunner(feeds, downloader, importer, rebuilder(store), store, 3, 3)) {
            assertTrue(runner.runCycle().allOk());
            assertTrue(runner.runCycle().allOk());
        }
        assertEquals(6, calls.get());
        try (var files = Files.list(temporary)) { assertEquals(0, files.count()); }
    }

    @Test
    void sourceFailureKeepsHealthyImportsAndCleansAllDownloads() throws IOException {
        var store = new FakePublication();
        FeedDownloader downloader = config -> {
            if (config.id().sourceId().equals("mobilis")) {
                throw new ImportFailure(ImportFailure.Kind.DOWNLOAD, "fixture failure");
            }
            return downloaded(config);
        };
        var importer = new ImportFeed(store, new FakeArchive(), (id, zip, sink) -> {});
        try (var runner = new ImportCycleRunner(feeds, downloader, importer, rebuilder(store), store, 3, 3)) {
            var result = runner.runCycle();
            assertFalse(result.allOk());
            assertEquals(2, result.successfulFeeds());
            assertEquals(List.of(feeds.get(0).id(), feeds.get(2).id()), store.published);
        }
        try (var files = Files.list(temporary)) { assertEquals(0, files.count()); }
    }

    @Test
    void unexpectedParserFailureIsNotConvertedIntoFeedFailureAndUnclaimedFilesAreCleaned() throws IOException {
        var arrivals = new CountDownLatch(3);
        var store = new FakePublication();
        FeedDownloader downloader = config -> {
            arrivals.countDown();
            await(arrivals);
            return downloaded(config);
        };
        var importer = new ImportFeed(store, new FakeArchive(), (id, zip, sink) -> {
            throw new IllegalStateException("programming error");
        });
        try (var runner = new ImportCycleRunner(feeds, downloader, importer, rebuilder(store), store, 3, 3)) {
            assertThrows(IllegalStateException.class, runner::runCycle);
        }
        try (var files = Files.list(temporary)) { assertEquals(0, files.count()); }
    }

    @Test
    void overlappingCycleIsSkippedAndShutdownInterruptsActualDownload() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var store = new FakePublication();
        FeedDownloader downloader = config -> {
            started.countDown();
            try {
                release.await();
                throw new AssertionError("Download finished without cancellation");
            } catch (InterruptedException failure) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
                throw new ImportFailure(ImportFailure.Kind.CANCELLED, "interrupted", failure);
            }
        };
        var importer = new ImportFeed(store, new FakeArchive(), (id, zip, sink) -> {});
        var runner = new ImportCycleRunner(List.of(feeds.getFirst()), downloader, importer, rebuilder(store), store, 1, 1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                var running = executor.submit(runner::runCycle);
                assertTrue(started.await(3, TimeUnit.SECONDS));
                assertTrue(runner.runCycle().skipped());
                runner.close();
                assertTrue(interrupted.await(3, TimeUnit.SECONDS));
                var failure = assertThrows(ExecutionException.class, () -> running.get(3, TimeUnit.SECONDS));
                assertEquals(ImportFailure.Kind.CANCELLED,
                        assertInstanceOf(ImportFailure.class, failure.getCause()).kind());
            } finally {
                release.countDown();
                runner.close();
            }
        }
    }

    @Test
    void oneFailedRebuildDoesNotStopTheNext() {
        var missing = outdated("mpk", "b");
        var damaged = outdated("mobilis", "c");
        var intact = outdated("tram", "d");
        var store = new FakePublication(missing, damaged, intact);
        var importer = new ImportFeed(store, new FakeArchive(), (id, zip, sink) -> {});
        var rebuilder = new RebuildOutdatedVersion(store, new ArchivedCopies(damaged, intact), (id, zip, sink) -> {
            assertDownloadsRemoved();
            if (id.equals(damaged.feed())) {
                throw new ImportFailure(ImportFailure.Kind.VALIDATION, "Cannot parse value from the file");
            }
        });
        try (var runner = new ImportCycleRunner(feeds, this::downloaded, importer, rebuilder, store, 3, 3)) {
            var warnings = warningsOf(() -> {
                var result = runner.runCycle();
                assertTrue(result.allOk());
                assertEquals(3, result.outcomes().size());
            });
            assertEquals(List.of(intact), store.rebuilt);
            assertEquals(List.of(
                    "Cannot rebuild feed krakow:mpk, hash " + missing.hash().value() + ": ARCHIVE",
                    "Cannot rebuild feed krakow:mobilis, hash " + damaged.hash().value() + ": VALIDATION"), warnings);
            assertTrue(runner.runCycle().allOk());
            assertEquals(List.of(intact, intact), store.rebuilt);
        }
    }

    @Test
    void shutdownEndsTheBackfillLoopImmediately() throws Exception {
        var first = outdated("mpk", "b");
        var second = outdated("mobilis", "c");
        var store = new FakePublication(first, second);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var importer = new ImportFeed(store, new FakeArchive(), (id, zip, sink) -> {});
        var rebuilder = new RebuildOutdatedVersion(store, new ArchivedCopies(first, second), (id, zip, sink) -> {
            started.countDown();
            try { assertTrue(release.await(10, TimeUnit.SECONDS), "Shutdown must interrupt the rebuild"); }
            catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
        });
        var runner = new ImportCycleRunner(feeds, this::downloaded, importer, rebuilder, store, 3, 3);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                var running = executor.submit(runner::runCycle);
                assertTrue(started.await(3, TimeUnit.SECONDS));
                assertTrue(runner.runCycle().skipped());
                runner.close();
                var failure = assertThrows(ExecutionException.class, () -> running.get(3, TimeUnit.SECONDS));
                assertEquals(ImportFailure.Kind.CANCELLED,
                        assertInstanceOf(ImportFailure.class, failure.getCause()).kind());
                assertEquals(List.of(first), store.rebuilt);
            } finally {
                release.countDown();
                runner.close();
            }
        }
    }

    @Test
    void unreadableVersionListKeepsTheImportResult() {
        var store = new FakePublication() {
            @Override public List<OutdatedVersion> outdatedVersions() {
                throw new ImportFailure(ImportFailure.Kind.PERSISTENCE, "Schedule database failed");
            }
        };
        var importer = new ImportFeed(store, new FakeArchive(), (id, zip, sink) -> {});
        try (var runner = new ImportCycleRunner(feeds, this::downloaded, importer, rebuilder(store), store, 3, 3)) {
            var warnings = warningsOf(() -> {
                var result = runner.runCycle();
                assertTrue(result.allOk());
                assertEquals(3, result.successfulFeeds());
            });
            assertEquals(List.of("Cannot list outdated versions: PERSISTENCE"), warnings);
            assertEquals(feeds.stream().map(FeedConfig::id).toList(), store.published);
        }
    }

    private static RebuildOutdatedVersion rebuilder(SchedulePublication store) {
        return new RebuildOutdatedVersion(store, new ArchivedCopies(), (id, zip, sink) -> {});
    }

    private static OutdatedVersion outdated(String source, String digit) {
        return new OutdatedVersion(feed(source).id(), new ScheduleHash(digit.repeat(64)));
    }

    private void assertDownloadsRemoved() {
        try (var files = Files.list(temporary)) { assertEquals(0, files.count()); }
        catch (IOException failure) { throw new AssertionError(failure); }
    }

    private static List<String> warningsOf(Runnable cycle) {
        var messages = new ArrayList<String>();
        var handler = new Handler() {
            @Override public void publish(LogRecord record) {
                if (record.getLevel() != java.util.logging.Level.WARNING) return;
                assertNull(record.getThrown());
                messages.add(MessageFormat.format(record.getMessage(), record.getParameters()));
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        var logger = Logger.getLogger(ImportCycleRunner.class.getName());
        logger.addHandler(handler);
        try { cycle.run(); }
        finally { logger.removeHandler(handler); }
        return messages;
    }

    private DownloadedFeed downloaded(FeedConfig config) {
        try {
            var path = Files.createTempFile(temporary, config.id().sourceId(), ".zip");
            return new DownloadedFeed(path, hash);
        } catch (IOException failure) { throw new AssertionError(failure); }
    }

    private static FeedConfig feed(String source) {
        return new FeedConfig(new FeedId("krakow", source), URI.create("https://fixture.test/" + source));
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(3, TimeUnit.SECONDS), "Downloads must overlap"); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
    }

    private static final class FakeArchive implements ArchiveStore {
        public void keep(DownloadedFeed download) {}
        public Path verifiedCopy(ScheduleHash hash) { return fail("import must not read archived copies"); }
    }

    private static final class ArchivedCopies implements ArchiveStore {
        private final Set<ScheduleHash> hashes = new HashSet<>();
        ArchivedCopies(OutdatedVersion... versions) {
            for (var version : versions) hashes.add(version.hash());
        }
        public void keep(DownloadedFeed download) { fail("backfill must not write to the archive"); }
        public Path verifiedCopy(ScheduleHash hash) {
            if (hashes.contains(hash)) return Path.of(hash.value() + ".zip");
            throw new ImportFailure(ImportFailure.Kind.ARCHIVE, "Cannot read archived ZIP");
        }
    }

    private static class FakePublication implements SchedulePublication {
        final List<FeedId> published = new ArrayList<>();
        final List<OutdatedVersion> rebuilt = new ArrayList<>();
        private final List<OutdatedVersion> outdated;
        FakePublication(OutdatedVersion... outdated) { this.outdated = List.of(outdated); }
        public void registerFeeds(Collection<FeedId> ids) {}
        public boolean isUpToDate(FeedId feed, ScheduleHash hash) { return false; }
        public PublicationOutcome publish(FeedId feed, ScheduleHash hash, Consumer<ScheduleWriter> load) {
            load.accept(null);
            published.add(feed);
            return PublicationOutcome.PUBLISHED;
        }
        public List<OutdatedVersion> outdatedVersions() { return outdated; }
        public PublicationOutcome rebuild(OutdatedVersion version, Consumer<ScheduleWriter> load) {
            assertTrue(outdated.contains(version), "import must not rebuild archived versions");
            load.accept(null);
            rebuilt.add(version);
            return PublicationOutcome.REBUILT;
        }
        public long purgeExpired(int size) { return 0; }
    }
}
