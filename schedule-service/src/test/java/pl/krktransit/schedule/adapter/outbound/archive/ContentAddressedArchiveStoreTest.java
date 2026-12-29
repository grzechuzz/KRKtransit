package pl.krktransit.schedule.adapter.outbound.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import pl.krktransit.schedule.application.importing.DownloadedFeed;
import pl.krktransit.schedule.application.importing.ImportFailure;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;

@Timeout(15)
class ContentAddressedArchiveStoreTest {
    private static final String CONTENT = "zip bytes";
    private static final String DAMAGED = "damaged bytes";
    private static final ScheduleHash HASH =
            new ScheduleHash("5b7a2754b389130e138d57ba83f1eae7f05a41c66becacfa2dd2060143ae66db");
    @TempDir Path directory;
    private Path archives;
    private Path archive;

    @BeforeEach
    void locateArchive() {
        archives = directory.resolve("archives");
        archive = archives.resolve(HASH.value() + ".zip");
    }

    @Test
    void archivesByHashAndRetainsDownloadedFile() throws IOException {
        var download = download(CONTENT);

        new ContentAddressedArchiveStore(archives).keep(download);

        assertThat(archive).hasContent(CONTENT);
        assertThat(download.path()).hasContent(CONTENT);
        assertOnlyArchiveRemains();
    }

    @Test
    void leavesACorrectCopyUntouchedAndSkipsTheDownload() throws IOException {
        archived(CONTENT);
        var archivedAt = FileTime.from(Instant.parse("2026-11-02T10:00:00Z"));
        Files.setLastModifiedTime(archive, archivedAt);
        var originalFile = fileKey();

        new ContentAddressedArchiveStore(archives).keep(missingDownload());

        assertThat(archive).hasContent(CONTENT);
        assertThat(Files.getLastModifiedTime(archive)).isEqualTo(archivedAt);
        assertThat(fileKey()).isEqualTo(originalFile);
        assertOnlyArchiveRemains();
    }

    @Test
    void replacesADamagedEmptyOrUnreadableCopy() throws IOException {
        var store = new ContentAddressedArchiveStore(archives);
        var download = download(CONTENT);

        archived(DAMAGED);
        store.keep(download);
        assertThat(archive).hasContent(CONTENT);

        archived("");
        store.keep(download);
        assertThat(archive).hasContent(CONTENT);

        Files.setPosixFilePermissions(archive, PosixFilePermissions.fromString("---------"));
        store.keep(download);
        assertThat(archive).hasContent(CONTENT);
        assertOnlyArchiveRemains();
    }

    @Test
    void rejectsADownloadWithTheWrongHashAndKeepsTheTarget() throws IOException {
        archived(DAMAGED);
        var download = download("other bytes");

        assertFailure(ImportFailure.Kind.ARCHIVE, () -> new ContentAddressedArchiveStore(archives).keep(download));

        assertThat(archive).hasContent(DAMAGED);
        assertOnlyArchiveRemains();
    }

    @Test
    void failedCopyLeavesTheOldFileAndNoTemporaryFiles() throws IOException {
        archived(DAMAGED);
        var unreadable = new DownloadedFeed(Files.createDirectory(directory.resolve("download.zip")), HASH);

        assertFailure(ImportFailure.Kind.ARCHIVE, () -> new ContentAddressedArchiveStore(archives).keep(unreadable));

        assertThat(archive).hasContent(DAMAGED);
        assertOnlyArchiveRemains();
    }

    @Test
    void interruptedReplacementLeavesOneWholeCopy() throws IOException {
        archived(DAMAGED);
        var download = download(CONTENT);
        var stoppedBefore = new ContentAddressedArchiveStore(archives, (temporary, target) -> {
            assertThat(temporary).hasContent(CONTENT);
            throw interrupted();
        });
        var stoppedAfter = new ContentAddressedArchiveStore(archives, (temporary, target) -> {
            ContentAddressedArchiveStore.replaceAtomically(temporary, target);
            throw interrupted();
        });

        assertCancelled(() -> stoppedBefore.keep(download));
        assertThat(archive).hasContent(DAMAGED);
        assertOnlyArchiveRemains();

        assertCancelled(() -> stoppedAfter.keep(download));
        assertThat(archive).hasContent(CONTENT);
        assertOnlyArchiveRemains();
    }

    @Test
    void interruptionWhileHashingIsCancelledNotTreatedAsDamage() throws IOException {
        archived(CONTENT);
        var store = new ContentAddressedArchiveStore(archives);

        Thread.currentThread().interrupt();
        assertCancelled(() -> store.keep(missingDownload()));
        Thread.currentThread().interrupt();
        assertCancelled(() -> store.verifiedCopy(HASH));

        assertThat(archive).hasContent(CONTENT);
        assertOnlyArchiveRemains();
    }

    @Test
    void readerDuringReplacementSeesAWholeFile() throws Exception {
        archived(DAMAGED);
        var download = download(CONTENT);
        var readyToReplace = new CountDownLatch(1);
        var readerStarted = new CountDownLatch(1);
        var store = new ContentAddressedArchiveStore(archives, (temporary, target) -> {
            readyToReplace.countDown();
            await(readerStarted);
            ContentAddressedArchiveStore.replaceAtomically(temporary, target);
        });

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var replacing = executor.submit(() -> store.keep(download));
            await(readyToReplace);
            try (var reader = Files.newInputStream(archive)) {
                var beginning = new String(reader.readNBytes(4), StandardCharsets.UTF_8);
                readerStarted.countDown();
                replacing.get(3, TimeUnit.SECONDS);

                assertThat(archive).hasContent(CONTENT);
                assertThat(beginning + new String(reader.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo(DAMAGED);
            } finally {
                readerStarted.countDown();
            }
        }
        assertOnlyArchiveRemains();
    }

    @Test
    void verifiedCopyRejectsAMissingOrDamagedFile() throws IOException {
        var store = new ContentAddressedArchiveStore(archives);
        assertFailure(ImportFailure.Kind.ARCHIVE, () -> store.verifiedCopy(HASH));
        assertThat(archives).doesNotExist();

        archived(DAMAGED);
        assertFailure(ImportFailure.Kind.ARCHIVE, () -> store.verifiedCopy(HASH));
        assertThat(archive).hasContent(DAMAGED);

        archived(CONTENT);
        assertThat(store.verifiedCopy(HASH)).isEqualTo(archive);
        assertOnlyArchiveRemains();
    }

    @Test
    void cleansIncompleteArchiveWhenInputFails() throws IOException {
        assertFailure(ImportFailure.Kind.ARCHIVE,
                () -> new ContentAddressedArchiveStore(archives).keep(missingDownload()));

        try (var entries = Files.list(archives)) { assertThat(entries).isEmpty(); }
    }

    @Test
    void rejectsDirectoryAtArchivePathInsteadOfReportingSuccess() throws IOException {
        Files.createDirectories(archive);
        var download = download(CONTENT);

        assertFailure(ImportFailure.Kind.ARCHIVE, () -> new ContentAddressedArchiveStore(archives).keep(download));

        assertThat(archive).isDirectory();
        assertThat(download.path()).hasContent(CONTENT);
        assertOnlyArchiveRemains();
    }

    private DownloadedFeed download(String content) throws IOException {
        return new DownloadedFeed(Files.writeString(directory.resolve("download.zip"), content), HASH);
    }

    private DownloadedFeed missingDownload() { return new DownloadedFeed(directory.resolve("missing.zip"), HASH); }

    private void archived(String content) throws IOException {
        Files.createDirectories(archives);
        Files.writeString(archive, content);
    }

    private Object fileKey() throws IOException { return Files.getAttribute(archive, "unix:ino"); }

    private void assertOnlyArchiveRemains() throws IOException {
        try (var entries = Files.list(archives)) { assertThat(entries).containsExactly(archive); }
    }

    private static void assertCancelled(ThrowingCallable action) {
        try {
            assertFailure(ImportFailure.Kind.CANCELLED, action);
        } finally {
            assertThat(Thread.interrupted()).isTrue();
        }
    }

    private static void assertFailure(ImportFailure.Kind kind, ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ImportFailure.class,
                failure -> assertThat(failure.kind()).isEqualTo(kind));
    }

    private static ImportFailure interrupted() {
        Thread.currentThread().interrupt();
        return new ImportFailure(ImportFailure.Kind.CANCELLED, "fixture interruption");
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }
}
