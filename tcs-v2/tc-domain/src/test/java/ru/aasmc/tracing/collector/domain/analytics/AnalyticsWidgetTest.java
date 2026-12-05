package ru.aasmc.tracing.collector.domain.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.Violations.assertViolation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.domain.criteria.AttributeCriteria;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

class AnalyticsWidgetTest {

    private static final UUID ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final Instant CREATED = Instant.parse("2026-12-05T10:00:00Z");
    private static final List<KeyValue> CRITERIA =
            List.of(new KeyValue("client_id", "web"), new KeyValue("env", "prod"));

    @Test
    @DisplayName("виджет трейсов допускает пустые критерии, а виджет операций сохраняет определение и группировку")
    void given_validWidgets_when_constructed_then_settingsRetained() {
        AnalyticsWidget traces = widget(AnalyticsMetricType.TRACES, null, null, List.of());
        AnalyticsWidget operations = widget(AnalyticsMetricType.OPERATIONS, "idp.login", "client_id", CRITERIA);

        assertThat(traces.criteria()).isEmpty();
        assertThat(operations.definitionName()).isEqualTo("idp.login");
        assertThat(operations.groupByKey()).isEqualTo("client_id");
        assertThat(operations.criteria()).containsExactlyElementsOf(CRITERIA);
    }

    @Test
    @DisplayName("виджет всех операций допускает отсутствие определения")
    void given_operationsWithoutDefinition_when_constructed_then_allDefinitionsAccepted() {
        AnalyticsWidget operations = widget(AnalyticsMetricType.OPERATIONS, null, null, List.of());

        assertThat(operations.metricType()).isEqualTo(AnalyticsMetricType.OPERATIONS);
        assertThat(operations.definitionName()).isNull();
    }

    @Test
    @DisplayName("критерии сохраняют порядок и защищены от изменения исходного и возвращённого списков")
    void given_mutableCriteria_when_constructed_then_defensiveImmutableCopy() {
        List<KeyValue> source = new ArrayList<>(CRITERIA);
        AnalyticsWidget widget = widget(AnalyticsMetricType.TRACES, null, null, source);

        source.clear();

        assertThat(widget.criteria()).containsExactlyElementsOf(CRITERIA);
        assertThatThrownBy(() -> widget.criteria().add(new KeyValue("x", "y")))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("допускает ровно двадцать критериев")
    void given_twentyCriteria_when_constructed_then_accepted() {
        List<KeyValue> criteria = IntStream.range(0, AttributeCriteria.MAX_SIZE)
                .mapToObj(index -> new KeyValue("key" + index, "value"))
                .toList();

        assertThat(widget(AnalyticsMetricType.TRACES, null, null, criteria).criteria())
                .hasSize(20);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t"})
    @DisplayName("отклоняет пустое имя")
    void given_blankName_when_constructed_then_invalidWidget(String name) {
        assertViolation(
                ViolationCode.INVALID_ANALYTICS_WIDGET,
                () -> new AnalyticsWidget(
                        ID, name, AnalyticsMetricType.TRACES, null, null, 0, true, 1, CREATED, CREATED, CRITERIA));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t"})
    @DisplayName("отклоняет пустые ключи и значения критериев")
    void given_blankCriterionPart_when_constructed_then_invalidWidget(String blank) {
        assertViolation(
                ViolationCode.INVALID_ANALYTICS_WIDGET,
                () -> widget(AnalyticsMetricType.TRACES, null, null, List.of(new KeyValue(blank, "value"))));
        assertViolation(
                ViolationCode.INVALID_ANALYTICS_WIDGET,
                () -> widget(AnalyticsMetricType.TRACES, null, null, List.of(new KeyValue("key", blank))));
    }

    @Test
    @DisplayName("отклоняет повторные пары и больше двадцати критериев")
    void given_duplicateOrTooManyCriteria_when_constructed_then_invalidWidget() {
        assertViolation(
                ViolationCode.INVALID_ANALYTICS_WIDGET,
                () -> widget(
                        AnalyticsMetricType.TRACES, null, null, List.of(CRITERIA.getFirst(), CRITERIA.getFirst())));
        List<KeyValue> tooMany = IntStream.rangeClosed(0, AttributeCriteria.MAX_SIZE)
                .mapToObj(index -> new KeyValue("key" + index, "value"))
                .toList();
        assertViolation(
                ViolationCode.INVALID_ANALYTICS_WIDGET, () -> widget(AnalyticsMetricType.TRACES, null, null, tooMany));
    }

    @Test
    @DisplayName("пустое определение запрещено, а виджет трейсов не принимает определение")
    void given_wrongDefinitionForMetric_when_constructed_then_invalidWidget() {
        assertViolation(
                ViolationCode.INVALID_ANALYTICS_WIDGET,
                () -> widget(AnalyticsMetricType.OPERATIONS, " ", null, CRITERIA));
        assertViolation(
                ViolationCode.INVALID_ANALYTICS_WIDGET,
                () -> widget(AnalyticsMetricType.TRACES, "idp.login", null, CRITERIA));
    }

    @Test
    @DisplayName("отклоняет пустую группировку, отрицательную позицию, нулевую версию и обратные метки времени")
    void given_invalidMetadata_when_constructed_then_invalidWidget() {
        assertViolation(
                ViolationCode.INVALID_ANALYTICS_WIDGET, () -> widget(AnalyticsMetricType.TRACES, null, " ", CRITERIA));
        assertViolation(
                ViolationCode.INVALID_ANALYTICS_WIDGET,
                () -> new AnalyticsWidget(
                        ID, "traces", AnalyticsMetricType.TRACES, null, null, -1, true, 1, CREATED, CREATED, CRITERIA));
        assertViolation(
                ViolationCode.INVALID_ANALYTICS_WIDGET,
                () -> new AnalyticsWidget(
                        ID, "traces", AnalyticsMetricType.TRACES, null, null, 0, true, 0, CREATED, CREATED, CRITERIA));
        assertViolation(
                ViolationCode.INVALID_ANALYTICS_WIDGET,
                () -> new AnalyticsWidget(
                        ID,
                        "traces",
                        AnalyticsMetricType.TRACES,
                        null,
                        null,
                        0,
                        true,
                        1,
                        CREATED,
                        CREATED.minusSeconds(1),
                        CRITERIA));
    }

    @Test
    @DisplayName("обязательные значения и элементы критериев не могут отсутствовать")
    void given_nullRequiredValues_when_constructed_then_nullPointerException() {
        assertThatThrownBy(() -> new AnalyticsWidget(
                        null, "traces", AnalyticsMetricType.TRACES, null, null, 0, true, 1, CREATED, CREATED, CRITERIA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new AnalyticsWidget(
                        ID, null, AnalyticsMetricType.TRACES, null, null, 0, true, 1, CREATED, CREATED, CRITERIA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> widget(null, null, null, CRITERIA)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new AnalyticsWidget(
                        ID, "traces", AnalyticsMetricType.TRACES, null, null, 0, true, 1, null, CREATED, CRITERIA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new AnalyticsWidget(
                        ID, "traces", AnalyticsMetricType.TRACES, null, null, 0, true, 1, CREATED, null, CRITERIA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> widget(AnalyticsMetricType.TRACES, null, null, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(
                        () -> widget(AnalyticsMetricType.TRACES, null, null, Arrays.asList(CRITERIA.getFirst(), null)))
                .isInstanceOf(NullPointerException.class);
    }

    private static AnalyticsWidget widget(
            @Nullable AnalyticsMetricType metricType,
            @Nullable String definitionName,
            @Nullable String groupByKey,
            @Nullable List<KeyValue> criteria) {
        return new AnalyticsWidget(
                ID, "traces", metricType, definitionName, groupByKey, 0, true, 1, CREATED, CREATED, criteria);
    }
}
