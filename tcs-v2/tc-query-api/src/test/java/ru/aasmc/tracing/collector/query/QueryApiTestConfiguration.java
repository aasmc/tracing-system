package ru.aasmc.tracing.collector.query;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.transport.OpenSearchTransport;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantTraceWriter;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchIndexRepository;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;

/** OpenSearch-only fixture writers и fault-injection clients для query-api contract tests. */
@TestConfiguration(proxyBeanMethods = false)
class QueryApiTestConfiguration {

    @Bean
    @Primary
    @ConditionalOnProperty("tc.test.opensearch-timeout")
    OpenSearchClient timeoutOpenSearchClient(OpenSearchTransport transport) {
        return new TimeoutOpenSearchClient(transport);
    }

    @Bean
    @Primary
    @ConditionalOnProperty("tc.test.mutating-client")
    OpenSearchClient mutatingOpenSearchClient(OpenSearchTransport transport) {
        return new MutatingOpenSearchClient(transport);
    }

    @Bean
    OpenSearchQueryFixtureWriter spanBatchWriter(
            OpenSearchClient client, OperationWorkRequestRepository workRequests, MeterRegistry registry, Clock clock) {
        return new OpenSearchQueryFixtureWriter(client, workRequests, registry, clock);
    }

    @Bean
    ImportantTraceWriter importantTraceWriter(
            OpenSearchClient client,
            OpenSearchQueryExecutor executor,
            OperationWorkRequestRepository workRequests,
            MeterRegistry registry) {
        return new OpenSearchImportantTraceWriter(client, executor, workRequests, registry, "tc");
    }

    @Bean
    OpenSearchOrdinaryFixture openSearchOrdinaryFixture(OpenSearchClient client) {
        return new OpenSearchOrdinaryFixture(client);
    }

    @Bean
    OpenSearchIndexRepository openSearchIndexRepository(OpenSearchClient client) {
        return new OpenSearchIndexRepository(client, "tc");
    }

    @Bean
    OpenSearchSchemaProvisioner openSearchSchemaProvisioner(OpenSearchClient client, Clock clock) {
        return new OpenSearchSchemaProvisioner(client, "tc", clock);
    }
}
