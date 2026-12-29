package pl.krktransit.schedule.adapter.outbound.gtfscsv;

import java.util.HashMap;
import java.util.Map;
import pl.krktransit.schedule.domain.feed.FeedId;

final class RejectedValues {
    private static final System.Logger LOG = System.getLogger(RejectedValues.class.getName());
    private final Map<String, Long> counts = new HashMap<>();

    void add(String column) {
        counts.merge(column, 1L, Long::sum);
    }

    void report(FeedId feed, GtfsTable table) {
        for (String column : table.optionalColumns()) {
            Long count = counts.get(column);
            if (count != null) {
                LOG.log(System.Logger.Level.WARNING, "Feed {0}: {1} invalid {2} values replaced with the default",
                        feed.toString(), count.toString(), column);
            }
        }
    }
}
