package pl.krktransit.stopevents.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;

class PoolHealthLineTest {
    @Test
    void skipsAPoolThatHasNotStartedYet() {
        try (var source = new HikariDataSource()) {
            source.setJdbcUrl("jdbc:postgresql://127.0.0.1:1/none");
            assertThat(PoolHealthLine.format("statistics", source)).isEmpty();
        }
    }
}
