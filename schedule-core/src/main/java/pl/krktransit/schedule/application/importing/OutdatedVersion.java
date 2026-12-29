package pl.krktransit.schedule.application.importing;

import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;

public record OutdatedVersion(FeedId feed, ScheduleHash hash) {}
