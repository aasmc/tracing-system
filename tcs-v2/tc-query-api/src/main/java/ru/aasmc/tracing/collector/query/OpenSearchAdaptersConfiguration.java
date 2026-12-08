package ru.aasmc.tracing.collector.query;

import java.time.Duration;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchAnalyticsRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchAttributeKeyRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchAttributeSearchRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchRequeueOperationWorkRequestRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceAttributeLinks;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceReader;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceSummaryRepository;
import ru.aasmc.tracing.collector.persistence.JdbcAnalyticsRepository;
import ru.aasmc.tracing.collector.persistence.JdbcOperationWorkRequestRepository;

/**
 * Регистрирует только ordinary OpenSearch readers/search. Important, settings, analytics aggregates и operation
 * adapters остаются в {@link PersistenceAdaptersConfiguration}; backend-переключателя и dual read здесь нет.
 */
@Configuration(proxyBeanMethods = false)
class OpenSearchAdaptersConfiguration {

    @Bean
    OpenSearchQueryExecutor openSearchQueryExecutor(OpenSearchClient client, QueryProperties properties) {
        Duration timeout = properties.statementTimeout();
        return new OpenSearchQueryExecutor(client, timeout, properties.queryPermits());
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
            OpenSearchAttributeKeyRepository keys,
            NamedParameterJdbcTemplate jdbc) {
        return new OpenSearchAnalyticsRepository(executor, search, keys, new JdbcAnalyticsRepository(jdbc), jdbc, "tc");
    }
}
