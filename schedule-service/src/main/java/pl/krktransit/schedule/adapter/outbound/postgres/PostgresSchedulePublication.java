package pl.krktransit.schedule.adapter.outbound.postgres;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import javax.sql.DataSource;
import pl.krktransit.schedule.application.importing.OutdatedVersion;
import pl.krktransit.schedule.application.importing.PublicationOutcome;
import pl.krktransit.schedule.application.port.SchedulePublication;
import pl.krktransit.schedule.application.port.ScheduleWriter;
import pl.krktransit.schedule.domain.feed.FeedId;
import pl.krktransit.schedule.domain.schedule.ScheduleHash;

public final class PostgresSchedulePublication implements SchedulePublication {
    private static final System.Logger LOG = System.getLogger(PostgresSchedulePublication.class.getName());
    private static final Duration RETENTION = Duration.ofHours(24);

    private final DataSource source;
    private final Clock clock;

    public PostgresSchedulePublication(DataSource source, Clock clock) {
        this.source = source;
        this.clock = clock;
    }

    @Override
    public void registerFeeds(Collection<FeedId> feeds) {
        try (var transaction = PostgresTransaction.write(source)) {
            ScheduleWriteLock.acquire(transaction.connection());
            for (FeedId feed : feeds) {
                PostgresVersions.register(transaction.connection(), feed);
            }
            transaction.commit();
        } catch (SQLException failure) {
            throw PostgresFailures.translate("register sources", failure);
        }
    }

    @Override
    public boolean isUpToDate(FeedId feed, ScheduleHash hash) {
        try (var transaction = PostgresTransaction.read(source)) {
            return PostgresVersions.isUpToDate(transaction.connection(), feed, hash);
        } catch (SQLException failure) {
            throw PostgresFailures.translate("read current version", failure);
        }
    }

    @Override
    public PublicationOutcome publish(FeedId feed, ScheduleHash hash, Consumer<ScheduleWriter> load) {
        PostgresFailures.requireNotInterrupted();
        try (var transaction = PostgresTransaction.write(source)) {
            ScheduleWriteLock.acquire(transaction.connection());
            PostgresVersions.register(transaction.connection(), feed);
            var registered = PostgresVersions.feed(transaction.connection(), feed);
            var stored = PostgresVersions.reusable(transaction.connection(), registered.feedKey(), hash);
            if (stored.isPresent() && stored.get().hasCurrentFormat()) {
                return reuse(transaction, registered, stored.get());
            }
            var versionImport = new PostgresVersionImport(transaction.connection(), clock, registered, hash, load);
            if (stored.isPresent() && registered.isCurrent(stored.get())) {
                commitImported(transaction, feed, hash, versionImport.rebuild(stored.get()));
                return PublicationOutcome.REBUILT;
            }
            commitImported(transaction, feed, hash, versionImport.publish(stored));
            return PublicationOutcome.PUBLISHED;
        } catch (SQLException failure) {
            throw PostgresFailures.translate("publish schedule", failure);
        }
    }

    private PublicationOutcome reuse(PostgresTransaction transaction, PostgresVersions.FeedVersion feed,
                                     PostgresVersions.StoredVersion stored) throws SQLException {
        if (feed.isCurrent(stored)) {
            transaction.commit();
            return PublicationOutcome.UNCHANGED;
        }
        PostgresFailures.requireNotInterrupted();
        PostgresVersions.activate(transaction.connection(), feed, stored.versionKey(), clock.instant());
        transaction.commit();
        return PublicationOutcome.REACTIVATED;
    }

    @Override
    public List<OutdatedVersion> outdatedVersions() {
        try (var transaction = PostgresTransaction.read(source)) {
            return PostgresVersions.outdated(transaction.connection(), retentionCutoff());
        } catch (SQLException failure) {
            throw PostgresFailures.translate("read outdated versions", failure);
        }
    }

    @Override
    public PublicationOutcome rebuild(OutdatedVersion version, Consumer<ScheduleWriter> load) {
        PostgresFailures.requireNotInterrupted();
        try (var transaction = PostgresTransaction.write(source)) {
            ScheduleWriteLock.acquire(transaction.connection());
            var registered = PostgresVersions.feed(transaction.connection(), version.feed());
            var stored = PostgresVersions.reusable(transaction.connection(), registered.feedKey(), version.hash());
            if (stored.isEmpty() || !stored.get().needsRebuild(retentionCutoff())) {
                transaction.commit();
                return PublicationOutcome.UNCHANGED;
            }
            var versionImport = new PostgresVersionImport(
                    transaction.connection(), clock, registered, version.hash(), load);
            commitImported(transaction, version.feed(), version.hash(), versionImport.rebuild(stored.get()));
            return PublicationOutcome.REBUILT;
        } catch (SQLException failure) {
            throw PostgresFailures.translate("rebuild schedule", failure);
        }
    }

    private Instant retentionCutoff() {
        return clock.instant().minus(RETENTION);
    }

    private static void commitImported(PostgresTransaction transaction, FeedId feed, ScheduleHash hash,
                                       PostgresCalendarWriter.WrittenCalendar calendar) throws SQLException {
        transaction.commit();
        warnAboutCalendar(feed, hash, calendar);
    }

    private static void warnAboutCalendar(FeedId feed, ScheduleHash hash,
                                          PostgresCalendarWriter.WrittenCalendar calendar) {
        if (calendar.issue() != null) {
            LOG.log(System.Logger.Level.WARNING, "Feed {0}, hash {1} has no calendar: {2}",
                    feed.toString(), hash.value(), calendar.issue().name());
        } else if (calendar.unknownServiceTrips() > 0) {
            LOG.log(System.Logger.Level.WARNING, "Feed {0}, hash {1}: {2} trips use services missing from the calendar",
                    feed.toString(), hash.value(), Long.toString(calendar.unknownServiceTrips()));
        }
    }

    @Override
    public long purgeExpired(int batchSize) {
        return new PostgresVersionPurger(source, clock).purge(batchSize);
    }
}
