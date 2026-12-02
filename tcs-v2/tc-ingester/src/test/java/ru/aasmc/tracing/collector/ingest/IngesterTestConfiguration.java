package ru.aasmc.tracing.collector.ingest;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import ru.aasmc.tracing.collector.ingest.decode.OtlpRecordDecoder;
import ru.aasmc.tracing.collector.ingest.partition.PartitionMaintainer;
import ru.aasmc.tracing.collector.ingest.write.IngestBatchBuilder;
import ru.aasmc.tracing.collector.ingest.write.ResourceWriteCache;
import ru.aasmc.tracing.collector.persistence.JdbcPartitionRepository;
import ru.aasmc.tracing.collector.persistence.JdbcSpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.ingest.RecordingDeadLetterPublisher;
import ru.aasmc.tracing.testinfra.RoleSwitchingDataSource;
import ru.aasmc.tracing.testinfra.TcContainers;

/**
 * Бины тестового контекста ingester'а. Datasource входит под суперпользователем контейнера и принимает роль
 * {@code TestRoles} на каждой выдаче соединения; адаптеры персистентности объявлены здесь, потому что их пакет
 * вне сканирования приложения. Сервисы собираются здесь из своих классов — боевую сборку подключает
 * конфигурация консьюмера, и тогда этот класс уходит.
 */
@TestConfiguration(proxyBeanMethods = false)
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
        return new RoleSwitchingDataSource(new HikariDataSource(config));
    }

    @Bean
    SpanBatchWriter spanBatchWriter(NamedParameterJdbcTemplate jdbc) {
        return new JdbcSpanBatchWriter(jdbc);
    }

    @Bean
    PartitionRepository partitionRepository(NamedParameterJdbcTemplate jdbc) {
        return new JdbcPartitionRepository(jdbc);
    }

    @Bean
    OtlpRecordDecoder otlpRecordDecoder() {
        return new OtlpRecordDecoder();
    }

    @Bean
    IngestBatchBuilder ingestBatchBuilder(IngesterProperties properties) {
        return new IngestBatchBuilder(
                properties.indexing().maxValueLength(), properties.indexing().maxValuesPerSpan());
    }

    @Bean
    ResourceWriteCache resourceWriteCache(IngesterProperties properties, Clock clock) {
        return new ResourceWriteCache(
                properties.retention().resourceRefreshInterval(),
                properties.retention().window(),
                clock);
    }

    @Bean
    RecordingDeadLetterPublisher deadLetterPublisher() {
        return new RecordingDeadLetterPublisher();
    }

    @Bean
    IngestService ingestService(
            OtlpRecordDecoder decoder,
            IngestBatchBuilder batchBuilder,
            SpanBatchWriter writer,
            ResourceWriteCache resourceCache,
            RecordingDeadLetterPublisher deadLetters,
            IngesterProperties properties,
            Clock clock) {
        return new IngestService(
                decoder,
                batchBuilder,
                writer,
                resourceCache,
                deadLetters,
                properties.retentionWindow(),
                properties.indexing().additionalKeys(),
                clock);
    }

    @Bean
    PartitionMaintainer partitionMaintainer(
            PartitionRepository partitions,
            IngesterProperties properties,
            Clock clock,
            PlatformTransactionManager transactionManager) {
        return new PartitionMaintainer(
                partitions,
                properties.retentionWindow(),
                properties.retention().dropLockTimeout(),
                properties.retention().resourceRefreshInterval(),
                clock,
                transactionManager);
    }
}
