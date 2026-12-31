package pl.krktransit.journeyplanner.application.timetable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.BUS;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.CURRENT;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.OLDER;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.OLDEST;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.TODAY;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.WINDOW;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.current;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.day;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.days;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.loadedFrom;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.missing;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.older;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.plan;
import static pl.krktransit.journeyplanner.application.timetable.ListedFeeds.withTrips;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import pl.krktransit.journeyplanner.application.port.ListedVersion;
import pl.krktransit.journeyplanner.application.port.ListedVersion.State;
import pl.krktransit.journeyplanner.domain.timetable.FeedId;
import pl.krktransit.journeyplanner.domain.timetable.VersionId;
import pl.krktransit.journeyplanner.support.SyntheticTimetable;

class VersionChoiceTest {
    @Test
    void currentVersionServesItsWholeCalendarIncludingDaysWithoutTrips() {
        Map<LocalDate, Integer> calendar = days(-3, 10);
        calendar.put(TODAY, 0);
        ListedVersion tram = new ListedVersion(SyntheticTimetable.version(SyntheticTimetable.TRAM, "tram"),
                Instant.EPOCH, Optional.empty(), State.READY, days(-1, 13));

        Map<FeedId, FeedPlan> plans = new VersionChoice(List.of(BUS)).choose(
                List.of(older(OLDER, days(-3, 13)), current(CURRENT, calendar), tram), WINDOW, Map.of(), Set.of());

        assertThat(plans).containsOnlyKeys(BUS);
        assertThat(plans.get(BUS)).isInstanceOf(FeedPlan.Load.class);
        LoadedDays target = plans.get(BUS).result().orElseThrow();
        assertThat(target.days()).hasSize(15).containsEntry(day(-1), withTrips(CURRENT))
                .containsEntry(TODAY, LoadedDays.Day.loaded(DayState.WITHOUT_TRIPS, CURRENT))
                .containsEntry(day(10), withTrips(CURRENT))
                .containsEntry(day(11), missing(DayState.NOT_COVERED))
                .containsEntry(day(13), missing(DayState.NOT_COVERED));
        assertThat(target.isLoaded(TODAY)).isTrue();
        assertThat(target.versions()).containsExactly(CURRENT);
    }

    @Test
    void yesterdayAndTodayComeFromTheNewestReadyOlderVersionThatContainsThem() {
        List<ListedVersion> listing = List.of(older(OLDER, days(0, 13)), current(CURRENT, days(1, 13)),
                older(OLDEST, days(-1, 13)));

        LoadedDays target = plan(listing, WINDOW, Optional.empty()).result().orElseThrow();

        assertThat(target.days()).containsEntry(day(-1), withTrips(OLDEST)).containsEntry(TODAY, withTrips(OLDER))
                .containsEntry(day(1), withTrips(CURRENT));
        assertThat(target.versions()).containsExactly(CURRENT, OLDER, OLDEST);
        assertThat(target.datesOf(OLDER)).containsExactly(TODAY);
    }

    @Test
    void rejectedOrUnreadyOlderVersionIsSkippedWithoutStoppingTheCurrentOne() {
        ListedVersion current = current(CURRENT, days(1, 13));
        ListedVersion oldest = older(OLDEST, days(0, 13));

        FeedPlan rejected = plan(List.of(oldest, older(OLDER, days(-1, 13)), current), WINDOW, Optional.empty(), OLDER);
        FeedPlan unready = plan(List.of(oldest, older(OLDER, State.NOT_READY, days(-1, 13)), current), WINDOW,
                Optional.empty());

        assertThat(rejected).isInstanceOf(FeedPlan.Load.class).isEqualTo(unready);
        assertThat(rejected.result().orElseThrow().days()).containsEntry(TODAY, withTrips(OLDEST))
                .containsEntry(day(-1), missing(DayState.NOT_LOADED)).containsEntry(day(1), withTrips(CURRENT));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unusableCurrentVersions")
    void unusableCurrentVersionKeepsThePreviousSetAndOnlyDropsDaysThatLeftTheWindow(
            String reason, List<ListedVersion> listing, Set<VersionId> rejected) {
        VersionId[] refused = rejected.toArray(VersionId[]::new);
        LoadedDays previous = loadedFrom(current(OLDER, days(-1, 13)));
        ServiceWindow tomorrow = new ServiceWindow(day(1));

        FeedPlan sameDay = plan(listing, WINDOW, Optional.of(previous), refused);
        FeedPlan nextDay = plan(listing, tomorrow, Optional.of(previous), refused);
        FeedPlan nextCycle = plan(listing, tomorrow, nextDay.result(), refused);

        assertThat(sameDay).isInstanceOf(FeedPlan.Keep.class);
        assertThat(sameDay.changes(Optional.of(previous))).isFalse();
        assertThat(nextDay.changes(Optional.of(previous))).isTrue();
        LoadedDays remaining = nextDay.result().orElseThrow();
        assertThat(remaining.days()).hasSize(15).doesNotContainKey(day(-1)).containsEntry(TODAY, withTrips(OLDER))
                .containsEntry(day(13), withTrips(OLDER)).containsEntry(day(14), missing(DayState.NOT_LOADED));
        assertThat(nextCycle.changes(nextDay.result())).isFalse();
        assertThat(plan(listing, WINDOW, Optional.empty(), refused)).isEqualTo(new FeedPlan.Unavailable(BUS));
        assertThat(plan(listing, new ServiceWindow(day(20)), Optional.of(previous), refused))
                .isEqualTo(new FeedPlan.Unavailable(BUS));
    }

    static Stream<Arguments> unusableCurrentVersions() {
        ListedVersion older = older(OLDER, days(-1, 13));
        return Stream.of(
                arguments("not ready", List.of(older, current(CURRENT, State.NOT_READY, Map.of())), Set.of()),
                arguments("unknown state", List.of(older, current(CURRENT, State.UNKNOWN, Map.of())), Set.of()),
                arguments("feed missing from the listing", List.of(), Set.of()),
                arguments("rejected", List.of(older, current(CURRENT, days(1, 14))), Set.of(CURRENT)));
    }

    @Test
    void newServiceDayAsksForTheNextDayAndAFailedLoadKeepsWhatIsStillInTheWindow() {
        List<ListedVersion> listing = List.of(current(CURRENT, days(-1, 14)));
        ServiceWindow beforeMidnight = ServiceWindow.at(Instant.parse("2027-01-12T22:59:59Z"));
        ServiceWindow afterMidnight = ServiceWindow.at(Instant.parse("2027-01-12T23:00:00Z"));
        Optional<LoadedDays> previous = plan(listing, beforeMidnight, Optional.empty()).result();

        FeedPlan next = plan(listing, afterMidnight, previous);

        assertThat(plan(listing, beforeMidnight, previous).changes(previous)).isFalse();
        assertThat(next).isInstanceOf(FeedPlan.Load.class);
        assertThat(next.changes(previous)).isTrue();
        assertThat(next.result().orElseThrow().datesOf(CURRENT)).hasSize(15).startsWith(TODAY).endsWith(day(14));

        FeedPlan failed = ((FeedPlan.Load) next).afterFailure(previous);
        assertThat(failed).isInstanceOf(FeedPlan.Keep.class);
        assertThat(failed.result().orElseThrow().datesOf(CURRENT)).hasSize(14).startsWith(TODAY).endsWith(day(13));
        assertThat(failed.result().orElseThrow().days()).containsEntry(day(14), missing(DayState.NOT_LOADED));
        FeedPlan retry = plan(listing, afterMidnight, failed.result());
        assertThat(retry).isEqualTo(next);
        assertThat(((FeedPlan.Load) retry).afterFailure(failed.result()).changes(failed.result())).isFalse();
        assertThat(((FeedPlan.Load) next).afterFailure(Optional.empty())).isEqualTo(new FeedPlan.Unavailable(BUS));
    }
}
