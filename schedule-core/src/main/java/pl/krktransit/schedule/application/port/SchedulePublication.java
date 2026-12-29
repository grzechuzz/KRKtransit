package pl.krktransit.schedule.application.port;

import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import pl.krktransit.schedule.application.importing.OutdatedVersion;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;
import pl.krktransit.schedule.application.importing.PublicationOutcome;

public interface SchedulePublication {
    void registerFeeds(Collection<FeedId> feeds);
    boolean isUpToDate(FeedId feed, ScheduleHash hash);
    PublicationOutcome publish(FeedId feed, ScheduleHash hash, Consumer<ScheduleWriter> load);
    List<OutdatedVersion> outdatedVersions();
    PublicationOutcome rebuild(OutdatedVersion version, Consumer<ScheduleWriter> load);
    long purgeExpired(int batchSize);
}
