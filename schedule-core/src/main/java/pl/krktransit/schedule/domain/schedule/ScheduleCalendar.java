package pl.krktransit.schedule.domain.schedule;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

public sealed interface ScheduleCalendar {
    int MAX_RANGE_DAYS = 800;

    static ScheduleCalendar of(Collection<WeeklyService> weekly, Collection<ServiceDateException> exceptions) {
        Map<String, WeeklyService> rules = new HashMap<>();
        Map<String, Set<LocalDate>> added = new HashMap<>();
        Map<String, Set<LocalDate>> removed = new HashMap<>();
        if (!collectRules(weekly, rules) || !collectExceptions(exceptions, added, removed)) {
            return new Unavailable(CalendarIssue.CONFLICTING_ENTRIES);
        }
        if (weekly.isEmpty() && exceptions.isEmpty()) return new Unavailable(CalendarIssue.NO_DATES);
        LocalDate first = rangeDates(weekly, exceptions).min(LocalDate::compareTo).orElseThrow();
        LocalDate last = rangeDates(weekly, exceptions).max(LocalDate::compareTo).orElseThrow();
        if (ChronoUnit.DAYS.between(first, last) >= MAX_RANGE_DAYS) {
            return new Unavailable(CalendarIssue.RANGE_TOO_LONG);
        }
        return new Available(rules, added, removed, first, last);
    }

    private static boolean collectRules(Collection<WeeklyService> weekly, Map<String, WeeklyService> rules) {
        for (WeeklyService rule : weekly) {
            WeeklyService previous = rules.putIfAbsent(rule.serviceId(), rule);
            if (previous != null && !previous.equals(rule)) return false;
        }
        return true;
    }

    private static boolean collectExceptions(Collection<ServiceDateException> exceptions,
                                             Map<String, Set<LocalDate>> added,
                                             Map<String, Set<LocalDate>> removed) {
        for (ServiceDateException exception : exceptions) {
            boolean adds = exception.type() == ServiceDateException.Type.ADDED;
            Set<LocalDate> opposite = (adds ? removed : added).getOrDefault(exception.serviceId(), Set.of());
            if (opposite.contains(exception.date())) return false;
            (adds ? added : removed).computeIfAbsent(exception.serviceId(), service -> new HashSet<>())
                    .add(exception.date());
        }
        return true;
    }

    private static Stream<LocalDate> rangeDates(Collection<WeeklyService> weekly,
                                                Collection<ServiceDateException> exceptions) {
        return Stream.concat(
                weekly.stream().flatMap(rule -> Stream.of(rule.startDate(), rule.endDate())),
                exceptions.stream().map(ServiceDateException::date));
    }

    record Unavailable(CalendarIssue issue) implements ScheduleCalendar {
        public Unavailable {
            Objects.requireNonNull(issue, "issue");
        }
    }

    final class Available implements ScheduleCalendar {
        private final Map<String, WeeklyService> rules;
        private final Map<String, Set<LocalDate>> added;
        private final Map<String, Set<LocalDate>> removed;
        private final Set<String> knownServices;
        private final LocalDate firstDate;
        private final LocalDate lastDate;

        private Available(Map<String, WeeklyService> rules, Map<String, Set<LocalDate>> added,
                          Map<String, Set<LocalDate>> removed, LocalDate firstDate, LocalDate lastDate) {
            this.rules = rules;
            this.added = added;
            this.removed = removed;
            this.firstDate = firstDate;
            this.lastDate = lastDate;
            Set<String> services = new HashSet<>(rules.keySet());
            services.addAll(added.keySet());
            services.addAll(removed.keySet());
            this.knownServices = Collections.unmodifiableSet(services);
        }

        public LocalDate firstDate() {
            return firstDate;
        }

        public LocalDate lastDate() {
            return lastDate;
        }

        public Set<String> knownServices() {
            return knownServices;
        }

        public void forEachServiceDay(BiConsumer<? super String, ? super LocalDate> receiver) {
            rules.values().forEach(rule -> emitWeeklyDays(rule, receiver));
            added.forEach((service, dates) -> emitAddedDays(service, dates, receiver));
        }

        private void emitWeeklyDays(WeeklyService rule, BiConsumer<? super String, ? super LocalDate> receiver) {
            Set<LocalDate> skipped = removed.getOrDefault(rule.serviceId(), Set.of());
            rule.startDate().datesUntil(rule.endDate().plusDays(1))
                    .filter(date -> rule.runsOn(date) && !skipped.contains(date))
                    .forEach(date -> receiver.accept(rule.serviceId(), date));
        }

        private void emitAddedDays(String service, Set<LocalDate> dates,
                                   BiConsumer<? super String, ? super LocalDate> receiver) {
            Optional<WeeklyService> rule = Optional.ofNullable(rules.get(service));
            dates.stream()
                    .filter(date -> rule.filter(weekly -> weekly.runsOn(date)).isEmpty())
                    .forEach(date -> receiver.accept(service, date));
        }
    }
}
