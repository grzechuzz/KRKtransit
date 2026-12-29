package pl.krktransit.schedule.application.importing;

import java.nio.file.Path;
import pl.krktransit.schedule.application.port.ArchiveStore;
import pl.krktransit.schedule.application.port.FeedParser;
import pl.krktransit.schedule.application.port.SchedulePublication;

public final class RebuildOutdatedVersion {
    private final SchedulePublication publication;
    private final ArchiveStore archives;
    private final FeedParser parser;

    public RebuildOutdatedVersion(SchedulePublication publication, ArchiveStore archives, FeedParser parser) {
        this.publication = publication;
        this.archives = archives;
        this.parser = parser;
    }

    public PublicationOutcome execute(OutdatedVersion version) {
        Path copy = archives.verifiedCopy(version.hash());
        return publication.rebuild(version, writer -> parser.parse(version.feed(), copy, writer));
    }
}
