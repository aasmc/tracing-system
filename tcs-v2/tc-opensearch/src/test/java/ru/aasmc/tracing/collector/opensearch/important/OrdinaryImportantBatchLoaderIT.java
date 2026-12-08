package ru.aasmc.tracing.collector.opensearch.important;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.transport.OpenSearchTransport;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OrdinaryImportantBatchLoaderIT {

    private static final TraceId FIRST = TraceId.parse("52000000000000000000000000000001");
    private static final TraceId LATE = TraceId.parse("52000000000000000000000000000002");

    private final OpenSearchTransport transport;
    private OpenSearchImportantFixture fixture;

    OrdinaryImportantBatchLoaderIT(OpenSearchTransport transport) {
        this.transport = transport;
    }

    @BeforeEach
    void setUp() throws Exception {
        fixture = new OpenSearchImportantFixture(client(), "tc-test-os-important-loader");
    }

    @AfterEach
    void cleanUp() throws Exception {
        fixture.close();
    }

    @Test
    @DisplayName("запись между семейными чтениями не попадает в общий snapshot batch")
    void mutationBetweenFamilyReadsIsOutsideSnapshot() throws Exception {
        fixture.write(batch(FIRST, "5200000000000001", "first"));
        AtomicInteger searches = new AtomicInteger();
        AtomicInteger mutations = new AtomicInteger();
        OpenSearchClient mutating = new OpenSearchClient(transport) {
            @Override
            public <TDocument> SearchResponse<TDocument> search(SearchRequest request, Class<TDocument> documentType)
                    throws IOException {
                if (searches.incrementAndGet() == 2) {
                    mutations.incrementAndGet();
                    fixture.write(batch(LATE, "5200000000000002", "late"));
                }
                return super.search(request, documentType);
            }
        };
        OrdinaryImportantBatchLoader loader = new OrdinaryImportantBatchLoader(
                new OpenSearchQueryExecutor(mutating, Duration.ofSeconds(5), 2), fixture.prefix);

        IngestBatch loaded =
                loader.load(List.of(FIRST.toUuid(), LATE.toUuid()), new IngestBatch(List.of(), List.of(), List.of()));

        assertThat(loaded.spans()).hasSize(1);
        assertThat(loaded.spans().getFirst().traceId()).isEqualTo(FIRST.toUuid());
        assertThat(loaded.attributes()).hasSize(1);
        assertThat(loaded.attributes().getFirst().traceId()).isEqualTo(FIRST.toUuid());
        assertThat(loaded.resources()).hasSize(1);
        assertThat(mutations).hasValue(1);
    }

    private OpenSearchClient client() {
        return new OpenSearchClient(transport);
    }

    private static IngestBatch batch(TraceId traceId, String spanId, String value) {
        Instant receivedAt = OpenSearchImportantFixture.NOW;
        return aBatch().receivedAt(receivedAt)
                .searchableKeys("client_id")
                .span(
                        aSpan().traceId(traceId)
                                .spanId(spanId)
                                .start(OpenSearchImportantFixture.DAY)
                                .attributes(attributes().put("client_id", value).build())
                                .build(),
                        "loader-service")
                .build();
    }
}
