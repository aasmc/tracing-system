package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import java.time.Duration;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantTraceAttributeLinks;
import ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantTraceReader;
import ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantTraceSearchRepository;
import ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantTraceSummaryRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchAnalyticsRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchAttributeKeyRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchAttributeSearchRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchRequeueOperationWorkRequestRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceAttributeLinks;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceReader;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceSummaryRepository;
import ru.aasmc.tracing.collector.opensearch.settings.OpenSearchAnalyticsWidgetRepository;
import ru.aasmc.tracing.collector.opensearch.settings.OpenSearchImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.JdbcAnalyticsRepository;
import ru.aasmc.tracing.collector.persistence.JdbcOperationWorkRequestRepository;

/**
 * Регистрирует ordinary/important readers, search и OpenSearch settings. Только operation projection остаётся в
 * {@link PersistenceAdaptersConfiguration}; backend-переключателя, dual write и PostgreSQL data migration здесь нет.
 */
@Configuration(proxyBeanMethods = false)
class OpenSearchAdaptersConfiguration {

    @Bean
    OpenSearchQueryExecutor openSearchQueryExecutor(OpenSearchClient client, QueryProperties properties) {
        Duration timeout = properties.statementTimeout();
        return new OpenSearchQueryExecutor(client, timeout, properties.queryPermits());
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
    OpenSearchTraceReader ordinaryTraceReader(OpenSearchClient client, OpenSearchQueryExecutor executor) {
        return new OpenSearchTraceReader(client, executor, "tc");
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
    OpenSearchRequeueOperationWorkRequestRepository openSearchOperationWorkRequestRepository(
            OpenSearchQueryExecutor executor, NamedParameterJdbcTemplate jdbc) {
        return new OpenSearchRequeueOperationWorkRequestRepository(
                executor, new JdbcOperationWorkRequestRepository(jdbc), "tc");
    }

    @Bean
    OpenSearchAnalyticsRepository openSearchAnalyticsRepository(
            OpenSearchQueryExecutor executor,
            OpenSearchAttributeSearchRepository search,
            OpenSearchAttributeKeyRepository keys) {
        return new OpenSearchAnalyticsRepository(executor, search, keys, "tc");
    }

    @Bean
    DelegatingAnalyticsRepository analyticsRepository(
            OpenSearchAnalyticsRepository openSearch,
            OpenSearchQueryExecutor executor,
            OpenSearchTraceAttributeLinks links,
            NamedParameterJdbcTemplate jdbc) {
        return new DelegatingAnalyticsRepository(
                openSearch, new JdbcAnalyticsRepository(jdbc), new OpenSearchOperationCriteria(executor, links, "tc"));
    }
}
