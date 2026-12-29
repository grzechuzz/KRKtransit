package pl.krktransit.schedule.adapter.outbound.archive;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import pl.krktransit.schedule.application.importing.DownloadedFeed;
import pl.krktransit.schedule.application.importing.ImportFailure;
import pl.krktransit.schedule.application.port.ArchiveStore;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;

public final class ContentAddressedArchiveStore implements ArchiveStore {
    private static final System.Logger LOG = System.getLogger(ContentAddressedArchiveStore.class.getName());
    private static final int BUFFER_BYTES = 128 * 1024;
    private final Path directory;
    private final Replacement replacement;

    public ContentAddressedArchiveStore(Path directory) {
        this(directory, ContentAddressedArchiveStore::replaceAtomically);
    }

    ContentAddressedArchiveStore(Path directory, Replacement replacement) {
        this.directory = directory;
        this.replacement = replacement;
    }

    @Override
    public void keep(DownloadedFeed download) {
        Path target = archivePath(download.hash());
        if (holdsIntactCopy(target, download.hash())) return;
        Path temporary = null;
        try {
            Files.createDirectories(directory);
            temporary = Files.createTempFile(directory, ".archive-", ".tmp");
            copy(download.path(), temporary);
            requireHash(temporary, download.hash());
            replacement.replace(temporary, target);
        } catch (IOException failure) {
            throw new ImportFailure(ImportFailure.Kind.ARCHIVE, "Cannot archive ZIP " + download.hash().value(), failure);
        } finally {
            cleanup(temporary);
        }
    }

    @Override
    public Path verifiedCopy(ScheduleHash hash) {
        Path copy = archivePath(hash);
        try {
            requireHash(copy, hash);
            return copy;
        } catch (IOException failure) {
            throw new ImportFailure(ImportFailure.Kind.ARCHIVE, "Cannot read archived ZIP " + hash.value(), failure);
        }
    }

    private Path archivePath(ScheduleHash hash) { return directory.resolve(hash.value() + ".zip"); }

    private boolean holdsIntactCopy(Path target, ScheduleHash hash) {
        if (!Files.isRegularFile(target)) return false;
        try {
            return hash(target).equals(hash);
        } catch (IOException failure) {
            LOG.log(System.Logger.Level.WARNING, "Cannot read archived ZIP {0}: {1}", target, failure.getMessage());
            return false;
        }
    }

    private void requireHash(Path path, ScheduleHash expected) throws IOException {
        if (!hash(path).equals(expected)) {
            throw new ImportFailure(ImportFailure.Kind.ARCHIVE, "ZIP content does not match hash " + expected.value());
        }
    }

    private ScheduleHash hash(Path path) throws IOException {
        MessageDigest digest = sha256();
        try (var input = Files.newInputStream(path)) {
            byte[] buffer = new byte[BUFFER_BYTES];
            int count;
            while ((count = input.read(buffer)) != -1) {
                checkCancellation();
                digest.update(buffer, 0, count);
            }
        }
        return new ScheduleHash(HexFormat.of().formatHex(digest.digest()));
    }

    private MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Java runtime must support SHA-256", failure);
        }
    }

    private void copy(Path source, Path target) throws IOException {
        try (var input = Files.newInputStream(source); var output = new FileOutputStream(target.toFile())) {
            byte[] buffer = new byte[BUFFER_BYTES];
            int count;
            while ((count = input.read(buffer)) != -1) {
                checkCancellation();
                output.write(buffer, 0, count);
            }
            output.getFD().sync();
        }
    }

    static void replaceAtomically(Path temporary, Path target) throws IOException {
        Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
    }

    private void cleanup(Path temporary) {
        if (temporary == null) return;
        try {
            Files.deleteIfExists(temporary);
        } catch (IOException failure) {
            LOG.log(System.Logger.Level.WARNING, "Cannot remove temporary archive {0}: {1}", temporary, failure.getMessage());
        }
    }

    private void checkCancellation() {
        if (Thread.currentThread().isInterrupted()) {
            throw new ImportFailure(ImportFailure.Kind.CANCELLED, "ZIP archiving interrupted");
        }
    }

    @FunctionalInterface
    interface Replacement { void replace(Path temporary, Path target) throws IOException; }
}
