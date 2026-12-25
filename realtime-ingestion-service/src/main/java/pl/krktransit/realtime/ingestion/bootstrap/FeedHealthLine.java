package pl.krktransit.realtime.ingestion.bootstrap;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import pl.krktransit.realtime.ingestion.application.collection.EntityRejection;
import pl.krktransit.realtime.ingestion.application.collection.FeedFreshness;
import pl.krktransit.realtime.ingestion.application.collection.FeedHealthSnapshot;
import pl.krktransit.realtime.ingestion.application.collection.PollResult;

final class FeedHealthLine {
    private FeedHealthLine() {}

    static String format(FeedHealthSnapshot feed, Instant now) {
        var line = new StringBuilder("event=feed_health feed=").append(feed.endpoint());
        appendPolls(line, feed.polls());
        line.append(" observations_1m=").append(feed.observations());
        appendRejections(line, feed.rejections());
        line.append(" consecutive_failures=").append(feed.consecutiveFailures());
        line.append(" loop_age_s=").append(age(feed.lastPoll(), now));
        line.append(" last_admit_age_s=").append(age(feed.lastAdmit(), now));
        feed.freshness().ifPresent(freshness -> appendFreshness(line, freshness, now));
        return line.toString();
    }

    private static void appendPolls(StringBuilder line, Map<PollResult.Outcome, Long> polls) {
        for (PollResult.Outcome outcome : PollResult.Outcome.values()) {
            line.append(' ').append(key(outcome)).append("_1m=").append(polls.getOrDefault(outcome, 0L));
        }
    }

    private static void appendRejections(StringBuilder line, Map<EntityRejection, Long> rejections) {
        for (EntityRejection reason : EntityRejection.values()) {
            line.append(" rejected_").append(key(reason)).append("_1m=").append(rejections.getOrDefault(reason, 0L));
        }
    }

    private static void appendFreshness(StringBuilder line, FeedFreshness freshness, Instant now) {
        appendAge(line, "header_age_s", freshness.headerTimestamp(), now);
        appendAge(line, "newest_entity_age_s", freshness.newestEntityTimestamp(), now);
        freshness.staleRatio().ifPresent(ratio -> line.append(" stale_ratio=").append(ratio(ratio)));
    }

    private static void appendAge(StringBuilder line, String key, Long epochSeconds, Instant now) {
        if (isKnown(epochSeconds)) line.append(' ').append(key).append('=').append(now.getEpochSecond() - epochSeconds);
    }

    private static boolean isKnown(Long epochSeconds) { return epochSeconds != null; }

    private static String ratio(double value) { return String.format(Locale.ROOT, "%.3f", value); }

    private static long age(Instant since, Instant now) {
        return Duration.between(since, now).toSeconds();
    }

    private static String key(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
