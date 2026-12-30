package pl.krktransit.journeyplanner.application.search;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import pl.krktransit.journeyplanner.domain.routing.RoutingPolicy;
import pl.krktransit.journeyplanner.domain.routing.SearchMode;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;

record SearchRange(SearchMode mode, Instant moment, RoutingPolicy policy) {
    private static final Duration SMALLEST_STEP = Duration.ofNanos(1);
    private static final LocalTime NIGHT_END = LocalTime.of(5, 0);

    List<Instant> slicesStartingBy(LocalDate lastDay) {
        return IntStream.range(0, policy.slices()).mapToObj(this::boundary)
                .filter(slice -> !dateOf(slice).isAfter(lastDay)).toList();
    }

    Optional<SearchedRange> covering(int slices) {
        return slices == 0 ? Optional.empty() : Optional.of(range(slices));
    }

    boolean isCompleteAfter(int slices) {
        return slices == policy.slices();
    }

    LocalDate requestedDate() {
        return dateOf(moment);
    }

    List<LocalDate> touchedDates() {
        SearchedRange whole = range(policy.slices());
        Instant last = switch (mode) {
            case DEPART_AT -> whole.to().minus(SMALLEST_STEP);
            case ARRIVE_BY -> whole.to();
        };
        return Stream.of(dateOf(whole.from()), dateOf(last)).distinct().toList();
    }

    Optional<LocalDate> dayOfNightTrips() {
        LocalDateTime start = LocalDateTime.ofInstant(range(policy.slices()).from(), ServiceDay.ZONE);
        return start.toLocalTime().isBefore(NIGHT_END)
                ? Optional.of(start.toLocalDate().minusDays(1)) : Optional.empty();
    }

    private SearchedRange range(int slices) {
        return switch (mode) {
            case DEPART_AT -> new SearchedRange(moment, boundary(slices));
            case ARRIVE_BY -> new SearchedRange(boundary(slices), moment);
        };
    }

    private Instant boundary(int slices) {
        Duration distance = policy.slice().multipliedBy(slices);
        return switch (mode) {
            case DEPART_AT -> moment.plus(distance);
            case ARRIVE_BY -> moment.minus(distance);
        };
    }

    private static LocalDate dateOf(Instant instant) {
        return ServiceDay.onLocalDateOf(instant).date();
    }
}
