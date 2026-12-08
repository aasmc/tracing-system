package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantTraceAttributeLinks;
import ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantTraceReader;
import ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantTraceSearchRepository;
import ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantTraceSummaryRepository;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchImportantOperationRepository;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchOperationProjectionRepository;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchOperationWorkRequestRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchAnalyticsRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchAttributeKeyRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchAttributeSearchRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceAttributeLinks;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceReader;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceSummaryRepository;
import ru.aasmc.tracing.collector.opensearch.settings.OpenSearchAnalyticsWidgetRepository;
import ru.aasmc.tracing.collector.opensearch.settings.OpenSearchImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;

/**
 * Регистрирует все production OpenSearch adapters, включая versioned work/projection/lease и exact analytics.
 * Production JDBC infrastructure, dual write и DelegatingAnalytics отсутствуют.
 */
@Configuration(proxyBeanMethods = false)
class OpenSearchAdaptersConfiguration {

    @Bean
    OpenSearchQueryExecutor openSearchQueryExecutor(OpenSearchClient client, QueryProperties properties) {
        Duration timeout = properties.statementTimeout();
        return new OpenSearchQueryExecutor(client, timeout, properties.queryPermits());
    }

    @Bean("operationProjectionOwner")
    String operationProjectionOwner() {
        return UUID.randomUUID().toString();
    }

    @Bean
    OpenSearchLeaseRepository openSearchLeaseRepository(OpenSearchClient client) {
        return new OpenSearchLeaseRepository(client, "tc");
    }

    @Bean
    OpenSearchOperationWorkRequestRepository operationWorkRequestRepository(
            OpenSearchClient client,
            OpenSearchQueryExecutor executor,
            OpenSearchLeaseRepository leases,
            String operationProjectionOwner,
            Clock clock) {
        return new OpenSearchOperationWorkRequestRepository(
                client, executor, leases, "tc", operationProjectionOwner, clock);
    }

    @Bean
    OpenSearchOperationProjectionRepository operationProjectionRepository(
            OpenSearchClient client,
            OpenSearchQueryExecutor executor,
            TraceSummaryRepository summaries,
            OpenSearchImportantTraceMetadataRepository importantMetadata,
            OpenSearchLeaseRepository leases,
            String operationProjectionOwner,
            Clock clock,
            OperationProjectionProperties properties) {
        return new OpenSearchOperationProjectionRepository(
                client,
                executor,
                summaries,
                importantMetadata,
                leases,
                "tc",
                operationProjectionOwner,
                clock,
                // Пять минут покрывают bounded batch начального backlog без refresh=wait_for на каждый trace.
                Duration.ofMinutes(5),
                Duration.ofMinutes(1));
    }

    @Bean
    OpenSearchImportantOperationRepository importantOperationRepository(
            OpenSearchQueryExecutor executor,
            OpenSearchOperationProjectionRepository projection,
            OpenSearchImportantTraceMetadataRepository importantMetadata) {
        return new OpenSearchImportantOperationRepository(executor, projection, importantMetadata, "tc");
    }

    @Bean
    OpenSearchImportantRuleRepository importantRuleRepository(
            OpenSearchClient client, OpenSearchQueryExecutor executor) {
        return new OpenSearchImportantRuleRepository(client, executor, "tc");
    }

    @Bean
    OpenSearchAnalyticsWidgetRepository analyticsWidgetRepository(
            OpenSearchClient client, OpenSearchQueryExecutor executor) {
        return new OpenSearchAnalyticsWidgetRepository(client, executor, "tc");
    }

    @Bean
    OpenSearchTraceReader ordinaryTraceReader(
            OpenSearchClient client, OpenSearchQueryExecutor executor, RetentionSettings retention) {
        return new OpenSearchTraceReader(client, executor, "tc", retention.partitionWidth());
    }

    @Bean
    OpenSearchTraceSummaryRepository ordinaryTraceSummaryRepository(OpenSearchQueryExecutor executor) {
        return new OpenSearchTraceSummaryRepository(executor, "tc");
    }

    @Bean
    OpenSearchTraceAttributeLinks ordinaryTraceAttributeLinks(OpenSearchQueryExecutor executor) {
        return new OpenSearchTraceAttributeLinks(executor, "tc");
    }

    @Bean
    OpenSearchImportantTraceMetadataRepository importantTraceMetadataRepository(OpenSearchClient client) {
        return new OpenSearchImportantTraceMetadataRepository(client, "tc");
    }

    @Bean
    OpenSearchImportantTraceReader importantTraceReader(
            OpenSearchQueryExecutor executor, OpenSearchImportantTraceMetadataRepository registry, Clock clock) {
        return new OpenSearchImportantTraceReader(executor, registry, clock, "tc");
    }

    @Bean
    OpenSearchImportantTraceSummaryRepository importantTraceSummaryRepository(
            OpenSearchQueryExecutor executor, OpenSearchImportantTraceMetadataRepository registry, Clock clock) {
        return new OpenSearchImportantTraceSummaryRepository(executor, registry, clock, "tc");
    }

    @Bean
    OpenSearchImportantTraceAttributeLinks importantTraceAttributeLinks(
            OpenSearchQueryExecutor executor, OpenSearchImportantTraceMetadataRepository registry, Clock clock) {
        return new OpenSearchImportantTraceAttributeLinks(executor, registry, clock, "tc");
    }

    @Bean
    OpenSearchImportantTraceSearchRepository importantTraceSearchRepository(
            OpenSearchQueryExecutor executor, QueryProperties properties) {
        return new OpenSearchImportantTraceSearchRepository(executor, "tc", properties.aggregationPageSize());
    }

    @Bean
    OpenSearchAttributeSearchRepository openSearchAttributeSearchRepository(
            OpenSearchQueryExecutor executor, QueryProperties properties) {
        return new OpenSearchAttributeSearchRepository(executor, "tc", properties.aggregationPageSize());
    }

    @Bean
    OpenSearchAttributeKeyRepository openSearchAttributeKeyRepository(
            OpenSearchQueryExecutor executor, QueryProperties properties) {
        return new OpenSearchAttributeKeyRepository(executor, "tc", properties.aggregationPageSize());
    }

    @Bean
    OpenSearchAnalyticsRepository openSearchAnalyticsRepository(
            OpenSearchQueryExecutor executor,
            OpenSearchAttributeSearchRepository search,
            OpenSearchAttributeKeyRepository keys,
            OpenSearchOperationProjectionRepository projection) {
        return new OpenSearchAnalyticsRepository(executor, search, keys, "tc", projection);
    }
}
