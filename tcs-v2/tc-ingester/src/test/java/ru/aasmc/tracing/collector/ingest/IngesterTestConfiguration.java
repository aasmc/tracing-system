package ru.aasmc.tracing.collector.ingest;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import ru.aasmc.tracing.collector.ingest.partition.OpenSearchIndexMaintainer;
import ru.aasmc.tracing.collector.ingest.partition.OrdinaryIndexMaintainer;
import ru.aasmc.tracing.collector.ingest.partition.PartitionMaintainer;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.persistence.JdbcPartitionRepository;
import ru.aasmc.tracing.collector.persistence.JdbcSpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.ingest.RecordingDeadLetterPublisher;
import ru.aasmc.tracing.testinfra.RoleSwitchingDataSource;
import ru.aasmc.tracing.testinfra.TcContainers;

/**
 * Тестовые двойники контекста ingester'а: вся боевая сборка приходит из {@link IngesterConfiguration} и
 * {@code IngesterKafkaConfiguration}. Здесь остаются только datasource под ролями {@code TestRoles} (вход под
 * суперпользователем контейнера, {@code SET ROLE} на каждой выдаче; без явной роли поток получает боевую
 * {@code tc_ingester} — так фоновые потоки слушателя и планировщика работают как в production) и записывающая
 * замена мёртвой очереди — она {@code @Primary}, поэтому сервис приёма получает её вместо Kafka-реализации.
 * JDBC ordinary writer включается только явным {@code tc.test.jdbc-writer=true} для role contract test;
 * остальные fixtures используют production OpenSearch writer без dual write. Репозиторий партиций делегирует JDBC
 * contract-вызовы и записывает роль в {@link AsyncRoleProbe}. Composite maintainer включается тем же opt-in свойством.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(JdbcPartitionRepository.class)
class IngesterTestConfiguration {

    @Bean(destroyMethod = "")
    DataSource dataSource() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(TcContainers.postgres().getJdbcUrl());
        config.setUsername(TcContainers.postgres().getUsername());
        config.setPassword(TcContainers.postgres().getPassword());
        config.setMaximumPoolSize(4);
        config.setPoolName("tc-ingester-it");
        // каждое соединение TCS работает в UTC; опция JDBC URL не побеждает зону JVM по умолчанию
        config.setConnectionInitSql("SET TIME ZONE 'UTC'");
        return new RoleSwitchingDataSource(new HikariDataSource(config), "tc_ingester");
    }

    /**
     * Записывающая замена мёртвой очереди; тесты реальной Kafka-публикации выключают её свойством
     * {@code tc.test.recording-dlq=false} — тогда сервис получает боевой {@code KafkaDeadLetterPublisher}.
     */
    @Bean
    @Primary
    @ConditionalOnProperty(name = "tc.test.recording-dlq", havingValue = "true", matchIfMissing = true)
    RecordingDeadLetterPublisher deadLetterPublisher() {
        return new RecordingDeadLetterPublisher();
    }

    @Bean
    @ConditionalOnProperty(name = "tc.test.jdbc-writer", havingValue = "true", matchIfMissing = false)
    PartitionMaintainer jdbcPartitionMaintainer(
            PartitionRepository partitions,
            IngesterProperties properties,
            Clock clock,
            PlatformTransactionManager transactionManager,
            MeterRegistry registry) {
        return new PartitionMaintainer(
                partitions,
                properties.retentionWindow(),
                properties.retention().dropLockTimeout(),
                properties.retention().resourceRefreshInterval(),
                clock,
                transactionManager,
                registry);
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "tc.test.jdbc-writer", havingValue = "true", matchIfMissing = false)
    OrdinaryIndexMaintainer compositeOrdinaryIndexMaintainer(
            OpenSearchIndexMaintainer openSearch, PartitionMaintainer jdbc) {
        return new OrdinaryIndexMaintainer() {
            @Override
            public boolean runOnce() {
                boolean openSearchRan = openSearch.runOnce();
                boolean jdbcRan = jdbc.runOnce();
                return openSearchRan || jdbcRan;
            }

            @Override
            public boolean ensureNow() {
                boolean openSearchEnsured = openSearch.ensureNow();
                boolean jdbcEnsured = jdbc.ensureNow();
                return openSearchEnsured || jdbcEnsured;
            }
        };
    }

    @Bean
    AsyncRoleProbe asyncRoleProbe() {
        return new AsyncRoleProbe();
    }

    /** Писатель спанов с наблюдением роли: вызывается на потоке слушателя Kafka внутри транзакции приёма. */
    @Bean
    @Primary
    @ConditionalOnProperty(name = "tc.test.jdbc-writer", havingValue = "true", matchIfMissing = false)
    SpanBatchWriter roleObservingSpanBatchWriter(
            NamedParameterJdbcTemplate jdbc, OperationWorkRequestRepository workRequests, AsyncRoleProbe probe) {
        SpanBatchWriter delegate = new JdbcSpanBatchWriter(jdbc, workRequests);
        return new SpanBatchWriter() {
            @Override
            public void write(IngestBatch batch) {
                probe.recordCurrent(jdbc);
                delegate.write(batch);
            }
        };
    }

    /** Репозиторий партиций с наблюдением роли: {@code tryLock} вызывается на потоке планировщика. */
    @Bean
    @Primary
    PartitionRepository roleObservingPartitionRepository(
            JdbcPartitionRepository delegate, NamedParameterJdbcTemplate jdbc, AsyncRoleProbe probe) {
        return new PartitionRepository() {
            @Override
            public boolean tryLock() {
                probe.recordCurrent(jdbc);
                return delegate.tryLock();
            }

            @Override
            public boolean tryLock(long lockKey) {
                probe.recordCurrent(jdbc);
                return delegate.tryLock(lockKey);
            }

            @Override
            public int ensure(Instant from, Instant until, Duration width) {
                return delegate.ensure(from, until, width);
            }

            @Override
            public int dropEndingBefore(Instant bound, Duration lockTimeout) {
                return delegate.dropEndingBefore(bound, lockTimeout);
            }

            @Override
            public Map<String, Integer> countEndingBefore(Instant bound) {
                return delegate.countEndingBefore(bound);
            }

            @Override
            public int deleteResourcesLastSeenBefore(Instant bound) {
                return delegate.deleteResourcesLastSeenBefore(bound);
            }

            @Override
            public void analyzeTables() {
                delegate.analyzeTables();
            }

            @Override
            public Optional<Instant> coveredUntil() {
                return delegate.coveredUntil();
            }
        };
    }
}
