package pl.krktransit.journeyplanner.bootstrap;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import pl.krktransit.journeyplanner.application.timetable.TimetableLimits;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;

@ConfigurationProperties("journey-planner")
public record JourneyPlannerProperties(List<Feed> feeds, Duration refreshInterval, int maximumTrips,
                                       int maximumStopTimes, String grpcToken, Schedule schedule) {
    public JourneyPlannerProperties {
        feeds = List.copyOf(feeds);
        requireFeeds(feeds);
        if (!refreshInterval.isPositive()) {
            throw new IllegalArgumentException("Refresh interval must be positive");
        }
        new TimetableLimits(maximumTrips, maximumStopTimes);
        grpcToken = usableToken(grpcToken, RefusedSetting.GRPC_TOKEN);
    }

    public List<FeedId> feedIds() {
        return feeds.stream().map(Feed::id).toList();
    }

    public TimetableLimits limits() {
        return new TimetableLimits(maximumTrips, maximumStopTimes);
    }

    @Override
    public String toString() {
        return "JourneyPlannerProperties[feeds=" + feeds + ", refreshInterval=" + refreshInterval
                + ", maximumTrips=" + maximumTrips + ", maximumStopTimes=" + maximumStopTimes
                + ", grpcToken=[REDACTED], schedule=" + schedule + "]";
    }

    private static String usableToken(String token, String setting) {
        if (token == null) {
            return "";
        }
        if (!token.chars().allMatch(JourneyPlannerProperties::isVisibleAscii)) {
            throw new RefusedSetting(setting);
        }
        return token;
    }

    private static boolean isVisibleAscii(int character) {
        return character >= '!' && character <= '~';
    }

    private static void requireFeeds(List<Feed> feeds) {
        if (feeds.isEmpty() || feeds.stream().map(Feed::id).distinct().count() != feeds.size()) {
            throw new IllegalArgumentException("Feeds must be nonempty and unique");
        }
    }

    public record Feed(String cityId, String sourceId) {
        public Feed {
            new FeedId(cityId, sourceId);
        }

        FeedId id() {
            return new FeedId(cityId, sourceId);
        }
    }

    public record Schedule(String address, String token) {
        public Schedule {
            if (address == null || address.isBlank()) {
                throw new RefusedSetting(RefusedSetting.SCHEDULE_ADDRESS);
            }
            token = usableToken(token, RefusedSetting.SCHEDULE_TOKEN);
        }

        @Override
        public String toString() {
            return "Schedule[address=" + address + ", token=[REDACTED]]";
        }
    }
}
