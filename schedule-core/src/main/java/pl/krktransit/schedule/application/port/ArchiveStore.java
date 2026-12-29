package pl.krktransit.schedule.application.port;

import java.nio.file.Path;
import pl.krktransit.schedule.application.importing.DownloadedFeed;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;

public interface ArchiveStore {
    void keep(DownloadedFeed download);
    Path verifiedCopy(ScheduleHash hash);
}
