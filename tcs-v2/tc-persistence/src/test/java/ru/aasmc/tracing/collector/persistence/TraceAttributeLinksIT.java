package ru.aasmc.tracing.collector.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperation;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.operation.OperationLinker;
import ru.aasmc.tracing.collector.domain.operation.WalkLimits;
import ru.aasmc.tracing.collector.domain.operation.WalkStart;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Сценарий IdP приходит по одному спану на трейс, сохранённому с идентификаторами трейсов и спанов, значениями и
 * временем начала из сценария, поэтому корреляции, которые возвращает порт, можно сравнивать со сценарием
 * напрямую. Идентификаторы спанов — из сценария (третий там приватный, поэтому его hex повторён здесь).
 */
@PersistenceIT
class TraceAttributeLinksIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant DAY = Instant.parse("2037-01-01T00:00:00Z");
    private static final List<String> DEFINITION_KEYS = List.of(IdpScenario.SESSION_KEY, IdpScenario.CODE_KEY);

    private final TraceAttributeLinks links;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;

    @Autowired
    TraceAttributeLinksIT(TraceAttributeLinks links, SpanBatchWriter writer, PartitionRepository partitions) {
        this.links = links;
        this.writer = writer;
        this.partitions = partitions;
    }

    @BeforeEach
    void queryRole() {
        TestRoles.asQuery();
    }

    @AfterEach
    void clearRole() {
        TestRoles.clear();
    }

    @Test
    @DisplayName("tracesWith находит трейсы с любым из значений, при лимите — с наименьшими идентификаторами")
    void given_idpTraces_when_tracesWith_then_matchingTraces() {
        writeIdpTraces();

        assertThat(links.tracesWith(List.of(IdpScenario.SESSION_VALUE), 10))
                .containsExactlyInAnyOrder(IdpScenario.T1, IdpScenario.T2);
        assertThat(links.tracesWith(List.of(IdpScenario.SESSION_VALUE, IdpScenario.CODE_VALUE), 10))
                .containsExactlyInAnyOrder(IdpScenario.T1, IdpScenario.T2, IdpScenario.T3);
        assertThat(links.tracesWith(List.of(IdpScenario.SESSION_VALUE), 1))
                .containsExactly(Stream.of(IdpScenario.T1, IdpScenario.T2)
                        .min(TraceId::compareTo)
                        .orElseThrow());
        assertThat(links.tracesWith(List.of(new KeyValue(IdpScenario.SESSION_KEY, "no-such-session")), 10))
                .isEmpty();
        assertThat(links.tracesWith(List.of(), 10)).isEmpty();
    }

    @Test
    @DisplayName("valuesOf возвращает ровно корреляции запрошенных ключей запрошенных трейсов")
    void given_idpTraces_when_valuesOf_then_onlyAskedKeys() {
        writeIdpTraces();

        List<Correlation> definitionValues =
                links.valuesOf(List.of(IdpScenario.T1, IdpScenario.T2, IdpScenario.T3), DEFINITION_KEYS);
        assertThat(tuples(definitionValues))
                .containsExactlyInAnyOrderElementsOf(tuples(IdpScenario.allStored().stream()
                        .filter(correlation -> DEFINITION_KEYS.contains(correlation.key()))
                        .toList()));

        assertThat(links.valuesOf(List.of(), DEFINITION_KEYS)).isEmpty();
        assertThat(links.valuesOf(List.of(IdpScenario.T1), List.of())).isEmpty();

        List<Correlation> ofOneTrace =
                links.valuesOf(List.of(IdpScenario.T1), List.of(IdpScenario.SESSION_KEY, "user_id"));
        assertThat(tuples(ofOneTrace))
                .containsExactlyInAnyOrderElementsOf(tuples(IdpScenario.allStored().stream()
                        .filter(correlation -> correlation.traceId().equals(IdpScenario.T1))
                        .filter(correlation ->
                                List.of(IdpScenario.SESSION_KEY, "user_id").contains(correlation.key()))
                        .toList()));
    }

    @Test
    @DisplayName("компоновщик операций над настоящим портом связывает три трейса IdP")
    void given_idpTraces_when_linkFromSessionValue_then_allThreeTracesConnected() {
        writeIdpTraces();
        OperationLinker linker = new OperationLinker(links, new WalkLimits(10, 8));

        BusinessOperation operation =
                linker.link(IdpScenario.IDP_LOGIN, new WalkStart.FromValue(IdpScenario.SESSION_VALUE));

        assertThat(operation.traces()).containsExactly(IdpScenario.T2, IdpScenario.T1, IdpScenario.T3);
        assertThat(operation.primaryValues()).containsExactly(IdpScenario.SESSION);
        assertThat(operation.truncated()).isFalse();
        assertThat(tuples(operation.correlations()))
                .containsExactlyInAnyOrderElementsOf(tuples(IdpScenario.allStored().stream()
                        .filter(correlation -> DEFINITION_KEYS.contains(correlation.key()))
                        .toList()));
    }

    private void writeIdpTraces() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(1)), WIDTH);
        writer.write(aBatch().receivedAt(DAY.plus(Duration.ofMinutes(10)))
                .searchableKeys(IdpScenario.SESSION_KEY, IdpScenario.CODE_KEY, "user_id", "client_id")
                .span(idpSpan(IdpScenario.T1, IdpScenario.T1_SPAN), "idp")
                .span(idpSpan(IdpScenario.T2, IdpScenario.T2_SPAN), "idp")
                .span(idpSpan(IdpScenario.T3, DomainIds.spanId("e457b5a2e4d86bd1")), "shop")
                .build());
        TestRoles.asQuery();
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
