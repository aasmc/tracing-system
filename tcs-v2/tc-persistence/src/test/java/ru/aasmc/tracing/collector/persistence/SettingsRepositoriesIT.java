package ru.aasmc.tracing.collector.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsWidget;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRetention;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.testinfra.TestRoles;

@PersistenceIT
class SettingsRepositoriesIT {

    private static final UUID WIDGET_ID = UUID.fromString("20000000-0000-0000-0000-000000000001");
    private static final UUID RULE_ID = UUID.fromString("20000000-0000-0000-0000-000000000002");
    private static final Instant CREATED = Instant.parse("2026-12-05T12:00:00Z");
    private static final List<KeyValue> CRITERIA =
            List.of(new KeyValue("client_id", "web"), new KeyValue("env", "prod"));

    private final AnalyticsWidgetRepository widgets;
    private final ImportantRuleRepository rules;
    private final RuntimeSettingsRevisionRepository revisions;
    private final NamedParameterJdbcTemplate jdbc;

    SettingsRepositoriesIT(
            AnalyticsWidgetRepository widgets,
            ImportantRuleRepository rules,
            RuntimeSettingsRevisionRepository revisions,
            NamedParameterJdbcTemplate jdbc) {
        this.widgets = widgets;
        this.rules = rules;
        this.revisions = revisions;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void cleanAndUseQueryRole() {
        cleanFixtures();
        TestRoles.asQuery();
    }

    @AfterEach
    void cleanUp() {
        cleanFixtures();
    }

    @Test
    @DisplayName("виджет сохраняет порядок критериев, заменяет их и отклоняет устаревшую версию")
    void given_widget_when_insertedUpdatedAndDeleted_then_roundTripAndOptimisticLocking() {
        AnalyticsWidget initial = widget(1, CRITERIA);
        widgets.insert(initial);

        assertThat(widgets.findById(WIDGET_ID)).contains(initial);
        assertThat(widgets.findAll()).contains(initial);

        AnalyticsWidget updated = widget(2, CRITERIA.reversed());
        assertThat(widgets.update(updated, 1)).isTrue();
        assertThat(widgets.findById(WIDGET_ID)).contains(updated);
        assertThat(updated.criteria()).containsExactlyElementsOf(CRITERIA.reversed());
        assertThat(widgets.update(widget(3, List.of()), 1)).isFalse();
        assertThat(widgets.delete(WIDGET_ID, 1)).isFalse();

        assertThat(widgets.delete(WIDGET_ID, 2)).isTrue();
        assertThat(widgets.findById(WIDGET_ID)).isEmpty();
    }

    @Test
    @DisplayName("виджет без критериев и общий виджет операций сохраняются с NULL definition")
    void given_widgetWithoutCriteriaOrDefinition_when_inserted_then_emptyCriteriaAndNullRetained() {
        AnalyticsWidget widget = new AnalyticsWidget(
                WIDGET_ID,
                "All operations",
                AnalyticsMetricType.OPERATIONS,
                null,
                null,
                0,
                true,
                1,
                CREATED,
                CREATED,
                List.of());

        widgets.insert(widget);

        assertThat(widgets.findById(WIDGET_ID)).contains(widget);
    }

    @Test
    @DisplayName("правило проходит CRUD, а ревизия атомарно увеличивается")
    void given_rule_when_crudAndRevision_then_orderAndVersionsRetained() {
        ImportantTraceRule initial = rule(1, CRITERIA);
        rules.insert(initial);
        assertThat(rules.findById(RULE_ID)).contains(initial);
        assertThat(rules.findAll()).contains(initial);

        ImportantTraceRule updated = rule(2, CRITERIA.reversed());
        assertThat(rules.update(updated, 1)).isTrue();
        assertThat(rules.findById(RULE_ID)).contains(updated);
        assertThat(rules.update(rule(3, CRITERIA), 1)).isFalse();
        assertThat(rules.delete(RULE_ID, 1)).isFalse();

        long before = revisions.increment();
        assertThat(revisions.increment()).isEqualTo(before + 1);
        assertThat(rules.delete(RULE_ID, 2)).isTrue();
        assertThat(rules.findById(RULE_ID)).isEmpty();
    }

    private static AnalyticsWidget widget(long version, List<KeyValue> criteria) {
        return new AnalyticsWidget(
                WIDGET_ID,
                "Traces",
                AnalyticsMetricType.TRACES,
                null,
                null,
                0,
                true,
                version,
                CREATED,
                CREATED.plusSeconds(version - 1),
                criteria);
    }

    private static ImportantTraceRule rule(long version, List<KeyValue> criteria) {
        return new ImportantTraceRule(
                RULE_ID,
                "Important users",
                new ImportantTraceRetention(Duration.ofDays(1)),
                true,
                version,
                CREATED,
                CREATED.plusSeconds(version - 1),
                criteria);
    }

    private void cleanFixtures() {
        TestRoles.clear();
        jdbc.update("DELETE FROM tc.analytics_widget WHERE id = :id", Map.of("id", WIDGET_ID));
        jdbc.update("DELETE FROM tc.important_rule WHERE id = :id", Map.of("id", RULE_ID));
    }
}
