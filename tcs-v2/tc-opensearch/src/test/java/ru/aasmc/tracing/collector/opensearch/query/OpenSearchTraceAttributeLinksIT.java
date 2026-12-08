package ru.aasmc.tracing.collector.opensearch.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperation;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.operation.OperationLinker;
import ru.aasmc.tracing.collector.domain.operation.WalkLimits;
import ru.aasmc.tracing.collector.domain.operation.WalkStart;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchTraceAttributeLinksIT {

    private static final List<String> DEFINITION_KEYS = List.of(IdpScenario.SESSION_KEY, IdpScenario.CODE_KEY);

    private final OpenSearchClient client;
    private OpenSearchQueryFixture fixture;

    OpenSearchTraceAttributeLinksIT(OpenSearchClient client) {
        this.client = client;
    }

    @BeforeEach
    void setUp() throws Exception {
        fixture = new OpenSearchQueryFixture(client, "tc-test-os-links", 2);
        writeIdpTraces();
    }

    @AfterEach
    void cleanUp() throws Exception {
        fixture.close();
    }

    @Test
    @DisplayName("точные pairs находят trace IDs и плоские correlations без N+1")
    void given_idpTraces_when_linksRead_then_exactPairsAndValues() {
        assertThat(fixture.links.tracesWith(List.of(IdpScenario.SESSION_VALUE, IdpScenario.CODE_VALUE), 10))
                .containsExactlyInAnyOrder(IdpScenario.T1, IdpScenario.T2, IdpScenario.T3);
        assertThat(fixture.links.tracesWith(List.of(IdpScenario.SESSION_VALUE), 1))
                .containsExactly(List.of(IdpScenario.T1, IdpScenario.T2).stream()
                        .min(TraceId::compareTo)
                        .orElseThrow());
        assertThat(fixture.links.tracesWith(List.of(new KeyValue(IdpScenario.SESSION_KEY, "absent")), 10))
                .isEmpty();

        List<Correlation> correlations =
                fixture.links.valuesOf(List.of(IdpScenario.T1, IdpScenario.T2, IdpScenario.T3), DEFINITION_KEYS);
        assertThat(tuples(correlations))
                .containsExactlyInAnyOrderElementsOf(tuples(IdpScenario.allStored().stream()
                        .filter(correlation -> DEFINITION_KEYS.contains(correlation.key()))
                        .toList()));
        assertThat(fixture.links.valuesOf(List.of(), DEFINITION_KEYS)).isEmpty();
        assertThat(fixture.links.valuesOf(List.of(IdpScenario.T1), List.of())).isEmpty();
    }

    @Test
    @DisplayName("OperationLinker сохраняет late bridge и split-trace связность трёх трейсов")
    void given_idpTraces_when_linkFromSessionValue_then_allThreeTracesConnected() {
        BusinessOperation operation = new OperationLinker(fixture.links, new WalkLimits(10, 8))
                .link(IdpScenario.IDP_LOGIN, new WalkStart.FromValue(IdpScenario.SESSION_VALUE));

        assertThat(operation.traces()).containsExactly(IdpScenario.T2, IdpScenario.T1, IdpScenario.T3);
        assertThat(operation.primaryValues()).containsExactly(IdpScenario.SESSION);
        assertThat(operation.truncated()).isFalse();
        assertThat(fixture.activePits()).isZero();
    }

    private void writeIdpTraces() throws Exception {
        fixture.write(aBatch().receivedAt(OpenSearchQueryFixture.NOW)
                .searchableKeys(IdpScenario.SESSION_KEY, IdpScenario.CODE_KEY, "user_id", "client_id")
                .span(idpSpan(IdpScenario.T1, IdpScenario.T1_SPAN), "idp")
                .span(idpSpan(IdpScenario.T2, IdpScenario.T2_SPAN), "idp")
                .span(idpSpan(IdpScenario.T3, DomainIds.spanId("e457b5a2e4d86bd1")), "shop")
                .build());
    }

    private static Span idpSpan(TraceId traceId, SpanId spanId) {
        List<Correlation> correlations = IdpScenario.allStored().stream()
                .filter(correlation -> correlation.traceId().equals(traceId))
                .toList();
        AttributesBuilder attributes = AttributesBuilder.attributes();
        correlations.forEach(correlation -> attributes.put(correlation.key(), correlation.value()));
        return SpanBuilder.aSpan()
                .traceId(traceId)
                .spanId(spanId.toHex())
                .name("idp-" + traceId.toHex().substring(0, 4))
                .start(correlations.getFirst().spanStart())
                .attributes(attributes.build())
                .build();
    }

    private static List<String> tuples(List<Correlation> correlations) {
        return correlations.stream()
                .map(correlation -> correlation.traceId().toHex()
                        + '|'
                        + correlation.key()
                        + '|'
                        + correlation.value()
                        + '|'
                        + correlation.spanStart())
                .toList();
    }
}
