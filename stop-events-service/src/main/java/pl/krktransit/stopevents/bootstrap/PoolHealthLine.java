package pl.krktransit.stopevents.bootstrap;

import com.zaxxer.hikari.HikariDataSource;
import java.util.Optional;

final class PoolHealthLine {
    private PoolHealthLine() {}

    static Optional<String> format(String pool, HikariDataSource source) {
        var bean = source.getHikariPoolMXBean();
        if (bean == null) return Optional.empty();
        return Optional.of("event=pool_health pool=" + pool + " active=" + bean.getActiveConnections()
                + " idle=" + bean.getIdleConnections() + " total=" + bean.getTotalConnections()
                + " pending=" + bean.getThreadsAwaitingConnection() + " max=" + source.getMaximumPoolSize());
    }
}
