package ru.aasmc.tracing.collector.ingest.important;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRetention;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.persistence.AttributeRow;

/**
 * Семантика классификатора: {@code AND} внутри правила, {@code OR} между правилами, совпадение по каноническим
 * значениям индекса в любом спане трейса.
 */
class ImportantTraceClassifierTest {

    private static final Instant T0 = Instant.parse("2026-12-05T10:00:00Z");
    private static final UUID TRACE_A = UUID.fromString("aa000000-0000-0000-0000-00000000000a");
    private static final UUID TRACE_B = UUID.fromString("bb000000-0000-0000-0000-00000000000b");

    private final ImportantTraceClassifier classifier = new ImportantTraceClassifier();

    @Test
    @DisplayName("правило совпадает, когда все его критерии есть среди атрибутов трейса")
    void given_allCriteriaPresent_when_classify_then_matched() {
        ImportantTraceRule rule = rule("vip", new KeyValue("user_id", "u-1"), new KeyValue("client_id", "web"));
        List<AttributeRow> attributes =
                List.of(attribute(TRACE_A, "user_id", "u-1"), attribute(TRACE_A, "client_id", "web"));

        Map<UUID, List<ImportantTraceRule>> matched = classifier.classify(attributes, List.of(rule));

        assertThat(matched).containsOnlyKeys(TRACE_A);
        assertThat(matched.get(TRACE_A)).containsExactly(rule);
    }

    @Test
    @DisplayName("не хватает одного критерия — совпадения нет: критерии внутри правила через AND")
    void given_oneCriterionMissing_when_classify_then_notMatched() {
        ImportantTraceRule rule = rule("vip", new KeyValue("user_id", "u-1"), new KeyValue("client_id", "web"));
        List<AttributeRow> attributes = List.of(attribute(TRACE_A, "user_id", "u-1"));

        assertThat(classifier.classify(attributes, List.of(rule))).isEmpty();
    }

    @Test
    @DisplayName("критерии одного правила могут лежать в разных спанах трейса")
    void given_criteriaInDifferentSpans_when_classify_then_matched() {
        ImportantTraceRule rule = rule("vip", new KeyValue("user_id", "u-1"), new KeyValue("client_id", "web"));
        List<AttributeRow> attributes =
                List.of(attribute(TRACE_A, "user_id", "u-1", 1L), attribute(TRACE_A, "client_id", "web", 2L));

        assertThat(classifier.classify(attributes, List.of(rule))).containsOnlyKeys(TRACE_A);
    }

    @Test
    @DisplayName("разные правила объединяются через OR: трейс важен при совпадении любого из них")
    void given_severalRules_when_classify_then_orSemantics() {
        ImportantTraceRule first = rule("first", new KeyValue("user_id", "u-1"));
        ImportantTraceRule second = rule("second", new KeyValue("client_id", "web"));
        List<AttributeRow> attributes =
                List.of(attribute(TRACE_A, "user_id", "u-1"), attribute(TRACE_B, "client_id", "web"));

        Map<UUID, List<ImportantTraceRule>> matched = classifier.classify(attributes, List.of(first, second));

        assertThat(matched.get(TRACE_A)).containsExactly(first);
        assertThat(matched.get(TRACE_B)).containsExactly(second);
    }

    @Test
    @DisplayName("трейс с двумя совпавшими правилами получает оба")
    void given_twoMatchingRules_when_classify_then_bothReturned() {
        ImportantTraceRule first = rule("first", new KeyValue("user_id", "u-1"));
        ImportantTraceRule second = rule("second", new KeyValue("user_id", "u-1"), new KeyValue("client_id", "web"));
        List<AttributeRow> attributes =
                List.of(attribute(TRACE_A, "user_id", "u-1"), attribute(TRACE_A, "client_id", "web"));

        Map<UUID, List<ImportantTraceRule>> matched = classifier.classify(attributes, List.of(first, second));

        assertThat(matched.get(TRACE_A)).containsExactly(first, second);
    }

    @Test
    @DisplayName("без атрибутов или без правил совпадений нет")
    void given_emptyInput_when_classify_then_noMatch() {
        ImportantTraceRule rule = rule("vip", new KeyValue("user_id", "u-1"));

        assertThat(classifier.classify(List.of(), List.of(rule))).isEmpty();
        assertThat(classifier.classify(List.of(attribute(TRACE_A, "user_id", "u-1")), List.of()))
                .isEmpty();
    }

    private static ImportantTraceRule rule(String name, KeyValue... criteria) {
        return new ImportantTraceRule(
                UUID.randomUUID(),
                name,
                new ImportantTraceRetention(Duration.ofHours(2)),
                true,
                1L,
                T0,
                T0,
                List.of(criteria));
    }

    private static AttributeRow attribute(UUID traceId, String key, String value) {
        return attribute(traceId, key, value, 1L);
    }

    private static AttributeRow attribute(UUID traceId, String key, String value, long spanId) {
        return new AttributeRow(T0, T0, spanId, traceId, key, value);
    }
}
