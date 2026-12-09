package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.DomainViolationException;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;
import ru.aasmc.tracing.collector.persistence.ImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder;
import ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestIds;

@QueryApiIT(
        properties = {
            "tcs.business-operations.definitions[0].name=idp.login",
            "tcs.business-operations.definitions[0].keys[0]=client_id"
        })
class SettingsServicesIT {

    private static final Instant DAY = Instant.parse("2036-08-01T10:00:00Z");

    private final AnalyticsSettingsService widgets;
    private final ImportantRuleSettingsService rules;
    private final ImportantRuleRepository ruleRepository;
    private final SpanBatchWriter writer;
    private final MutableClock clock;
    private final String prefix = TestIds.name("a2-service");
    private final String indexedKey = TestIds.name("a2-settings-key");

    SettingsServicesIT(
            AnalyticsSettingsService widgets,
            ImportantRuleSettingsService rules,
            ImportantRuleRepository ruleRepository,
            SpanBatchWriter writer,
            MutableClock clock) {
        this.widgets = widgets;
        this.rules = rules;
        this.ruleRepository = ruleRepository;
        this.writer = writer;
        this.clock = clock;
    }

    @BeforeEach
    void seedIndexedKey() {
        clock.setInstant(DAY.plus(Duration.ofHours(1)));
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(DAY.plus(Duration.ofMinutes(35)))
                .searchableKeys(indexedKey)
                .span(
                        SpanBuilder.aSpan()
                                .traceId(TestTraces.traceId())
                                .spanId(TestTraces.spanId().toHex())
                                .start(DAY.plus(Duration.ofMinutes(30)))
                                .attributes(AttributesBuilder.attributes()
                                        .put(indexedKey, "one")
                                        .build())
                                .build(),
                        "settings-test")
                .build());
    }

    @AfterEach
    void cleanUp() {
        clock.reset();
    }

    @Test
    @DisplayName("CRUD виджета сохраняет порядок критериев и отклоняет устаревшие версии")
    void given_widget_when_crudWithStaleVersions_then_orderedCriteriaAndStableErrors() {
        AnalyticsWidgetResponse created = widgets.create(widgetCreate(criteria()));
        assertThat(created.version()).isEqualTo(1);
        assertThat(widgets.list()).extracting(AnalyticsWidgetResponse::id).contains(created.id());

        AnalyticsWidgetResponse updated =
                widgets.update(created.id(), widgetUpdate(1, criteria().reversed()));
        assertThat(updated.version()).isEqualTo(2);
        assertThat(updated.criteria()).containsExactlyElementsOf(criteria().reversed());
        assertViolation(
                QueryErrorCode.SETTINGS_VERSION_CONFLICT,
                () -> widgets.update(created.id(), widgetUpdate(1, criteria())));
        assertViolation(QueryErrorCode.SETTINGS_VERSION_CONFLICT, () -> widgets.delete(created.id(), 1));

        widgets.delete(created.id(), 2);
        assertViolation(
                QueryErrorCode.WIDGET_NOT_FOUND, () -> widgets.update(created.id(), widgetUpdate(2, criteria())));
        assertViolation(QueryErrorCode.WIDGET_NOT_FOUND, () -> widgets.delete(created.id(), 2));
    }

    @Test
    @DisplayName("общий виджет операций допускает NULL definition, а неизвестные ссылки отклоняются")
    void given_widgetReferences_when_create_then_allOperationsAndValidationPaths() {
        AnalyticsWidgetCreateRequest allOperations = new AnalyticsWidgetCreateRequest(
                prefix + "operations", AnalyticsMetricType.OPERATIONS, null, null, 0, true, List.of());
        AnalyticsWidgetResponse created = widgets.create(allOperations);
        assertThat(created.definitionName()).isNull();

        AnalyticsWidgetCreateRequest unknownDefinition = new AnalyticsWidgetCreateRequest(
                prefix + "unknown-definition",
                AnalyticsMetricType.OPERATIONS,
                "no.such.operation",
                null,
                1,
                true,
                List.of());
        assertViolation(QueryErrorCode.UNKNOWN_WIDGET_DEFINITION, () -> widgets.create(unknownDefinition));

        AnalyticsWidgetCreateRequest unknownKey = new AnalyticsWidgetCreateRequest(
                prefix + "unknown-key", AnalyticsMetricType.TRACES, null, "no.such.key", 2, true, List.of());
        assertViolation(QueryErrorCode.UNKNOWN_ATTRIBUTE_KEY, () -> widgets.create(unknownKey));
    }

    @Test
    @DisplayName("CRUD правила сохраняет optimistic versions и немедленно виден следующему list")
    void given_rule_when_crud_then_versionsAndErrorsWithoutRevision() {
        ImportantRuleResponse created = rules.create(ruleCreate());
        assertThat(rules.list()).extracting(ImportantRuleResponse::id).contains(created.id());

        ImportantRuleResponse updated = rules.update(created.id(), ruleUpdate(1));
        assertThat(updated.version()).isEqualTo(2);
        assertThat(updated.criteria()).containsExactlyElementsOf(criteria().reversed());

        assertViolation(QueryErrorCode.SETTINGS_VERSION_CONFLICT, () -> rules.update(created.id(), ruleUpdate(1)));
        assertViolation(QueryErrorCode.SETTINGS_VERSION_CONFLICT, () -> rules.delete(created.id(), 1));

        rules.delete(created.id(), 2);
        assertViolation(QueryErrorCode.IMPORTANT_RULE_NOT_FOUND, () -> rules.update(created.id(), ruleUpdate(2)));
        assertViolation(QueryErrorCode.IMPORTANT_RULE_NOT_FOUND, () -> rules.delete(created.id(), 2));
    }

    @Test
    @DisplayName("доменная ошибка правила не изменяет OpenSearch-хранилище")
    void given_emptyRuleCriteria_when_create_then_domainViolationAndNoStorageChange() {
        int initial = rules.list().size();
        ImportantRuleCreateRequest invalid =
                new ImportantRuleCreateRequest(prefix + "invalid", Duration.ofDays(1), true, List.of());

        assertThatThrownBy(() -> rules.create(invalid)).isInstanceOf(DomainViolationException.class);
        assertThat(rules.list()).hasSize(initial);
    }

    private AnalyticsWidgetCreateRequest widgetCreate(List<AttributeCriterion> criteria) {
        return new AnalyticsWidgetCreateRequest(
                prefix + "widget", AnalyticsMetricType.TRACES, null, null, 0, true, criteria);
    }

    private AnalyticsWidgetUpdateRequest widgetUpdate(long version, List<AttributeCriterion> criteria) {
        return new AnalyticsWidgetUpdateRequest(
                prefix + "widget", AnalyticsMetricType.TRACES, null, null, 0, true, version, criteria);
    }

    private ImportantRuleCreateRequest ruleCreate() {
        return new ImportantRuleCreateRequest(prefix + "rule", Duration.ofDays(1), true, criteria());
    }

    private ImportantRuleUpdateRequest ruleUpdate(long version) {
        return new ImportantRuleUpdateRequest(
                prefix + "rule", Duration.ofDays(2), true, version, criteria().reversed());
    }

    private static void assertViolation(QueryErrorCode code, Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        QueryViolationException.class,
                        exception -> assertThat(exception.code()).isEqualTo(code));
    }

    private List<AttributeCriterion> criteria() {
        return List.of(new AttributeCriterion(indexedKey, "one"), new AttributeCriterion(indexedKey, "two"));
    }
}
