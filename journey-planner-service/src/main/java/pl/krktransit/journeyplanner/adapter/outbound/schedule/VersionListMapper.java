package pl.krktransit.journeyplanner.adapter.outbound.schedule;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import pl.krktransit.journeyplanner.application.port.ListedVersion;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.schedule.contracts.v1.ListScheduleVersionsResponse;
import pl.krktransit.schedule.contracts.v1.ProjectionState;
import pl.krktransit.schedule.contracts.v1.ScheduleVersion;
import pl.krktransit.schedule.contracts.v1.ServiceDay;

final class VersionListMapper {
    List<ListedVersion> map(ListScheduleVersionsResponse response) {
        return response.getVersionsList().stream().map(VersionListMapper::version).toList();
    }

    private static ListedVersion version(ScheduleVersion source) {
        var feed = new FeedId(source.getFeedId().getCityId(), source.getFeedId().getSourceId());
        Optional<Instant> availableUntil = source.hasAvailableUntil()
                ? Optional.of(instant(source.getAvailableUntil())) : Optional.empty();
        return new ListedVersion(new VersionId(feed, source.getHash()), instant(source.getPublishedAt()),
                availableUntil, state(source.getState()), days(source.getDaysList()));
    }

    private static Map<LocalDate, Integer> days(List<ServiceDay> days) {
        return days.stream().collect(Collectors.toMap(day -> LocalDate.parse(day.getDate()),
                ServiceDay::getTripsCount, Integer::sum));
    }

    private static Instant instant(Timestamp timestamp) {
        return Instant.ofEpochSecond(timestamp.getSeconds(), timestamp.getNanos());
    }

    private static ListedVersion.State state(ProjectionState state) {
        return switch (state) {
            case PROJECTION_STATE_READY -> ListedVersion.State.READY;
            case PROJECTION_STATE_NOT_READY -> ListedVersion.State.NOT_READY;
            case PROJECTION_STATE_NO_CALENDAR -> ListedVersion.State.NO_CALENDAR;
            case PROJECTION_STATE_UNSPECIFIED, UNRECOGNIZED -> ListedVersion.State.UNKNOWN;
        };
    }
}
