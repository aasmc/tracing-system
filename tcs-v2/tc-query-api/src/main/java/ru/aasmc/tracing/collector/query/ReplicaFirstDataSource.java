package ru.aasmc.tracing.collector.query;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Datasource чтений с отказоустойчивостью: обычно соединения выдаёт реплика, а когда её проверка здоровья не
 * проходит — primary. Проверка — валидация соединения реплики; её результат кэшируется на
 * {@code tcs.query.fallback-health-cache-ttl}, чтобы не платить проверкой за каждое соединение, а время читается
 * из бина {@code Clock}, поэтому тесты управляют сроком кэша.
 */
class ReplicaFirstDataSource extends DelegatingDataSource {

    /** Таймаут валидации соединения реплики в секундах: проверка не должна сама стать долгим запросом. */
    private static final int VALIDATION_TIMEOUT_SECONDS = 2;

    private final HikariDataSource replica;
    private final HikariDataSource primary;
    private final Duration healthCacheTtl;
    private final Clock clock;

    private volatile boolean replicaHealthy = true;
    private volatile Instant checkedAt = Instant.MIN;

    ReplicaFirstDataSource(HikariDataSource replica, HikariDataSource primary, Duration healthCacheTtl, Clock clock) {
        super(replica);
        this.replica = replica;
        this.primary = primary;
        this.healthCacheTtl = healthCacheTtl;
        this.clock = clock;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return replicaHealthy() ? super.getConnection() : primary.getConnection();
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return replicaHealthy() ? super.getConnection(username, password) : primary.getConnection(username, password);
    }

    /** Закрывает оба пула; вызывается контейнером при остановке. */
    public void close() {
        replica.close();
        primary.close();
    }

    private boolean replicaHealthy() {
        Instant now = clock.instant();
        if (now.isBefore(checkedAt.plus(healthCacheTtl))) {
            return replicaHealthy;
        }
        synchronized (this) {
            if (now.isBefore(checkedAt.plus(healthCacheTtl))) {
                return replicaHealthy;
            }
            try (Connection connection = replica.getConnection()) {
                replicaHealthy = connection.isValid(VALIDATION_TIMEOUT_SECONDS);
            } catch (SQLException exception) {
                replicaHealthy = false;
            }
            checkedAt = now;
            return replicaHealthy;
        }
    }
}
