package ru.aasmc.tracing.collector.domain.important;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.Violations.assertViolation;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.domain.criteria.AttributeCriteria;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

class ImportantTraceRuleTest {

    private static final UUID ID = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private static final Instant CREATED = Instant.parse("2026-12-05T10:00:00Z");
    private static final ImportantTraceRetention RETENTION = new ImportantTraceRetention(Duration.ofDays(7));
    private static final List<KeyValue> CRITERIA = List.of(new KeyValue("user_id", "user-000"));

    @Test
    @DisplayName("правило сохраняет срок, признак включённости и упорядоченную неизменяемую копию критериев")
    void given_validRule_when_constructed_then_settingsRetained() {
        List<KeyValue> source = new ArrayList<>(CRITERIA);
        ImportantTraceRule rule =
                new ImportantTraceRule(ID, "Важный пользователь", RETENTION, true, 1, CREATED, CREATED, source);

        source.clear();

        assertThat(rule.retention()).isEqualTo(RETENTION);
        assertThat(rule.enabled()).isTrue();
        assertThat(rule.criteria()).containsExactlyElementsOf(CRITERIA);
        assertThatThrownBy(() -> rule.criteria().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("отклоняет пустое имя и отсутствие критериев")
    void given_blankNameOrNoCriteria_when_constructed_then_invalidRule() {
        assertViolation(ViolationCode.INVALID_IMPORTANT_TRACE_RULE, () -> rule(" ", CRITERIA));
        assertViolation(ViolationCode.INVALID_IMPORTANT_TRACE_RULE, () -> rule("rule", List.of()));
    }

    @Test
    @DisplayName("отклоняет дубли и больше двадцати критериев")
    void given_duplicateOrTooManyCriteria_when_constructed_then_invalidRule() {
        assertViolation(
                ViolationCode.INVALID_IMPORTANT_TRACE_RULE,
                () -> rule("rule", List.of(CRITERIA.getFirst(), CRITERIA.getFirst())));
        List<KeyValue> tooMany = IntStream.rangeClosed(0, AttributeCriteria.MAX_SIZE)
                .mapToObj(index -> new KeyValue("key" + index, "value"))
                .toList();
        assertViolation(ViolationCode.INVALID_IMPORTANT_TRACE_RULE, () -> rule("rule", tooMany));
    }

    @Test
    @DisplayName("отклоняет нулевую версию и изменение раньше создания")
    void given_invalidMetadata_when_constructed_then_invalidRule() {
        assertViolation(
                ViolationCode.INVALID_IMPORTANT_TRACE_RULE,
                () -> new ImportantTraceRule(ID, "rule", RETENTION, true, 0, CREATED, CREATED, CRITERIA));
        assertViolation(
                ViolationCode.INVALID_IMPORTANT_TRACE_RULE,
                () -> new ImportantTraceRule(
                        ID, "rule", RETENTION, true, 1, CREATED, CREATED.minusSeconds(1), CRITERIA));
    }

    @Test
    @DisplayName("обязательные значения и элементы критериев не могут отсутствовать")
    void given_nullRequiredValues_when_constructed_then_nullPointerException() {
        assertThatThrownBy(() -> new ImportantTraceRule(null, "rule", RETENTION, true, 1, CREATED, CREATED, CRITERIA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> rule(null, CRITERIA)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ImportantTraceRule(ID, "rule", null, true, 1, CREATED, CREATED, CRITERIA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ImportantTraceRule(ID, "rule", RETENTION, true, 1, null, CREATED, CRITERIA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ImportantTraceRule(ID, "rule", RETENTION, true, 1, CREATED, null, CRITERIA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> rule("rule", null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> rule("rule", Arrays.asList(CRITERIA.getFirst(), null)))
                .isInstanceOf(NullPointerException.class);
    }

    private static ImportantTraceRule rule(@Nullable String name, @Nullable List<KeyValue> criteria) {
        return new ImportantTraceRule(ID, name, RETENTION, true, 1, CREATED, CREATED, criteria);
    }
}
