package ru.aasmc.tracing.collector.opensearch.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchAttributeKeyRepositoryIT {

    private final OpenSearchClient client;
    private OpenSearchQueryFixture fixture;

    OpenSearchAttributeKeyRepositoryIT(OpenSearchClient client) {
        this.client = client;
    }

    @BeforeEach
    void setUp() throws Exception {
        fixture = new OpenSearchQueryFixture(client, "tc-test-os-autocomplete", 2);
        fixture.write(aBatch().receivedAt(OpenSearchQueryFixture.NOW)
                .searchableKeys("auto.alpha", "auto.beta", "auto.multi")
                .span(
                        aSpan().traceId(TraceId.parse("%032x".formatted(1)))
                                .spanId("0000000000000001")
                                .start(OpenSearchQueryFixture.NOW)
                                .attributes(attributes()
                                        .put("auto.alpha", "a")
                                        .put("auto.hidden", "hidden")
                                        .put("auto.multi", "gamma2")
                                        .build())
                                .build(),
                        "auto")
                .span(
                        aSpan().traceId(TraceId.parse("%032x".formatted(2)))
                                .spanId("0000000000000002")
                                .start(OpenSearchQueryFixture.NOW)
                                .attributes(attributes()
                                        .put("auto.beta", "b")
                                        .put("auto.multi", "gamma1")
                                        .build())
                                .build(),
                        "auto")
                .span(
                        aSpan().traceId(TraceId.parse("%032x".formatted(3)))
                                .spanId("0000000000000003")
                                .start(OpenSearchQueryFixture.NOW)
                                .attributes(attributes()
                                        .put("auto.multi", "gamma1")
                                        .put("auto.multi", "beta")
                                        .build())
                                .build(),
                        "auto")
                .build());
    }

    @AfterEach
    void cleanUp() throws Exception {
        fixture.close();
    }

    @Test
    @DisplayName("keys и values — точные distinct composite streams с prefix, порядком и limit")
    void given_indexedAttributes_when_autocomplete_then_exactKeysAndValues() throws Exception {
        assertThat(fixture.keys.keysSeen())
                .contains("auto.alpha", "auto.beta", "auto.multi")
                .doesNotContain("auto.hidden")
                .isSorted()
                .doesNotHaveDuplicates();
        assertThat(fixture.keys.attributeValues("auto.multi", "", 2)).containsExactly("beta", "gamma1");
        assertThat(fixture.keys.attributeValues("auto.multi", "ga", 20)).containsExactly("gamma1", "gamma2");
        assertThat(fixture.keys.attributeValues("auto.multi", "absent", 20)).isEmpty();
        assertThat(fixture.activePits()).isZero();
    }
}
