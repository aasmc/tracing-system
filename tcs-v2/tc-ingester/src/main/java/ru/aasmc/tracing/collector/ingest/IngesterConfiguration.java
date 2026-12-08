package ru.aasmc.tracing.collector.ingest;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import ru.aasmc.tracing.collector.ingest.decode.OtlpRecordDecoder;
import ru.aasmc.tracing.collector.ingest.important.ImportantBackfill;
import ru.aasmc.tracing.collector.ingest.important.ImportantRulesCache;
import ru.aasmc.tracing.collector.ingest.important.ImportantTraceClassifier;
import ru.aasmc.tracing.collector.ingest.important.ImportantTraceIngest;
import ru.aasmc.tracing.collector.ingest.important.ImportantTraceMaintenance;
import ru.aasmc.tracing.collector.ingest.important.ImportantTraceMaintenanceScheduler;
import ru.aasmc.tracing.collector.ingest.kafka.DeadLetterPublisher;
import ru.aasmc.tracing.collector.ingest.kafka.KafkaDeadLetterPublisher;
import ru.aasmc.tracing.collector.ingest.partition.OpenSearchIndexMaintainer;
import ru.aasmc.tracing.collector.ingest.partition.OrdinaryIndexMaintainer;
import ru.aasmc.tracing.collector.ingest.partition.PartitionMaintenanceScheduler;
import ru.aasmc.tracing.collector.ingest.partition.StartupPartitionMaintenance;
import ru.aasmc.tracing.collector.ingest.write.IngestBatchBuilder;
import ru.aasmc.tracing.collector.ingest.write.ResourceWriteCache;
import ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantTraceWriter;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchOperationWorkRequestRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchIndexRepository;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;
import ru.aasmc.tracing.collector.opensearch.settings.OpenSearchImportantRuleRepository;
import ru.aasmc.tracing.collector.opensearch.write.OpenSearchSpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;

/**
 * Боевая сборка ingester'а: декодер, построитель пакетов, кеш ресурсов, сервис приёма, мёртвая очередь и
 * обслуживание OpenSearch indices. OpenSearch адаптеры регистрируются явно, без JDBC dual write и DataSource.
 * Kafka-часть — в {@code IngesterKafkaConfiguration}.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class IngesterConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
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
                properties.retention().partitionWidth(),
                clock);
    }

    @Bean
    KafkaDeadLetterPublisher kafkaDeadLetterPublisher(
            KafkaTemplate<String, byte[]> kafkaTemplate, IngesterProperties properties) {
        return new KafkaDeadLetterPublisher(
                kafkaTemplate,
                properties.ingest().deadLetterTopic(),
                properties.ingest().deadLetterSendTimeout());
    }

    @Bean
    OpenSearchLeaseRepository openSearchLeaseRepository(OpenSearchClient client) {
        return new OpenSearchLeaseRepository(client, "tc");
    }

    /** Единственная production work queue; ingest только публикует versions и не создаёт JDBC dual write. */
    @Bean
    OpenSearchOperationWorkRequestRepository operationWorkRequestRepository(
            OpenSearchClient client, OpenSearchQueryExecutor executor, OpenSearchLeaseRepository leases, Clock clock) {
        return new OpenSearchOperationWorkRequestRepository(client, executor, leases, "tc", "ingester-writer", clock);
    }

    @Bean
    SpanBatchWriter openSearchSpanBatchWriter(
            OpenSearchClient client,
            OperationWorkRequestRepository workRequests,
            ResourceWriteCache resourceCache,
            MeterRegistry registry,
            IngesterProperties properties) {
        return new OpenSearchSpanBatchWriter(
                client,
                workRequests,
                "tc",
                registry,
                resourceCache::isStale,
                properties.retention().partitionWidth());
    }

    /** Ограничивает important ordinary/backfill чтения двумя короткими PIT и пятисекундным server timeout. */
    @Bean
    OpenSearchQueryExecutor openSearchQueryExecutor(OpenSearchClient client) {
        return new OpenSearchQueryExecutor(client, Duration.ofSeconds(5), 2);
    }

    /** Заменяет JDBC important writer production OpenSearch registry/copies без dual write. */
    @Bean
    ImportantTraceWriter importantTraceWriter(
            OpenSearchClient client,
            OpenSearchQueryExecutor executor,
            OperationWorkRequestRepository workRequests,
            MeterRegistry registry) {
        return new OpenSearchImportantTraceWriter(client, executor, workRequests, registry, "tc");
    }

    @Bean
    IngestService ingestService(
            OtlpRecordDecoder decoder,
            IngestBatchBuilder batchBuilder,
            SpanBatchWriter writer,
            ResourceWriteCache resourceCache,
            DeadLetterPublisher deadLetters,
            IngesterProperties properties,
            Clock clock,
            ImportantTraceIngest importantIngest) {
        return new IngestService(
                decoder,
                batchBuilder,
                writer,
                resourceCache,
                deadLetters,
                properties.retentionWindow(),
                properties.indexing().additionalKeys(),
                clock,
                importantIngest);
    }

    /** Единственный production адаптер правил; JDBC settings и revision repository больше не регистрируются. */
    @Bean
    OpenSearchImportantRuleRepository importantRuleRepository(
            OpenSearchClient client, OpenSearchQueryExecutor executor) {
        return new OpenSearchImportantRuleRepository(client, executor, "tc");
    }

    /** Каждый ingest batch получает новый согласованный PIT snapshot без revision shortcut. */
    @Bean
    ImportantRulesCache importantRulesCache(OpenSearchImportantRuleRepository rules) {
        return new ImportantRulesCache(rules);
    }

    @Bean
    ImportantTraceClassifier importantTraceClassifier() {
        return new ImportantTraceClassifier();
    }

    @Bean
    ImportantTraceIngest importantTraceIngest(
            ImportantRulesCache rulesCache, ImportantTraceClassifier classifier, ImportantTraceWriter writer) {
        return new ImportantTraceIngest(rulesCache, classifier, writer);
    }

    @Bean
    ImportantBackfill importantBackfill(
            ImportantRulesCache rulesCache,
            ImportantTraceWriter writer,
            IngesterProperties properties,
            MeterRegistry registry) {
        return new ImportantBackfill(rulesCache, writer, properties.important().backfillBatchSize(), registry);
    }

    @Bean
    ImportantTraceMaintenance importantTraceMaintenance(
            ImportantTraceWriter writer,
            ImportantBackfill backfill,
            OpenSearchLeaseRepository leases,
            IngesterProperties properties,
            Clock clock,
            MeterRegistry registry) {
        return new ImportantTraceMaintenance(
                writer,
                backfill,
                leases,
                properties.important().cleanupBatchSize(),
                clock,
                registry,
                UUID.randomUUID().toString(),
                Duration.ofMinutes(5));
    }

    @Bean
    ImportantTraceMaintenanceScheduler importantTraceMaintenanceScheduler(ImportantTraceMaintenance maintenance) {
        return new ImportantTraceMaintenanceScheduler(maintenance);
    }

    @Bean
    IngestMetrics ingestMetrics(MeterRegistry registry) {
        return new IngestMetrics(registry);
    }

    @Bean
    OpenSearchIndexMaintainer partitionMaintainer(
            OpenSearchClient client,
            IngesterProperties properties,
            Clock clock,
            MeterRegistry registry,
            @Value("${tcs.opensearch.schema.refresh-interval:1s}") Duration searchRefreshInterval) {
        return new OpenSearchIndexMaintainer(
                new OpenSearchSchemaProvisioner(
                        client, "tc", clock, properties.retention().partitionWidth(), searchRefreshInterval),
                new OpenSearchIndexRepository(
                        client, "tc", properties.retention().partitionWidth()),
                new OpenSearchLeaseRepository(client, "tc"),
                properties.retentionWindow(),
                clock,
                registry,
                UUID.randomUUID().toString(),
                properties.retention().maintenanceInterval().multipliedBy(2));
    }

    @Bean
    StartupPartitionMaintenance startupPartitionMaintenance(OrdinaryIndexMaintainer maintainer) {
        return new StartupPartitionMaintenance(maintainer);
    }

    @Bean
    PartitionMaintenanceScheduler partitionMaintenanceScheduler(OrdinaryIndexMaintainer maintainer) {
        return new PartitionMaintenanceScheduler(maintainer);
    }
}
