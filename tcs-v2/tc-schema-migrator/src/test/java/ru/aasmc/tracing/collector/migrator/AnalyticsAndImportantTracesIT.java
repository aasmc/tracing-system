package ru.aasmc.tracing.collector.migrator;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** Ограничения и каскады долговременных таблиц на настоящем PostgreSQL. */
@MigratorIT
class AnalyticsAndImportantTracesIT {

    private static final UUID WIDGET_ID = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID RULE_ID = UUID.fromString("10000000-0000-0000-0000-000000000002");
    private static final UUID TRACE_ID = UUID.fromString("10000000-0000-0000-0000-000000000003");
    private static final UUID OPERATION_ID = UUID.fromString("10000000-0000-0000-0000-000000000004");
    private static final UUID INVALID_ID = UUID.fromString("10000000-0000-0000-0000-000000000005");
    private static final long SPAN_ID = 101;
    private static final long RESOURCE_HASH = 102;
    private static final OffsetDateTime CREATED = OffsetDateTime.parse("2026-12-05T10:00:00Z");
    private static final String CHECKPOINT_DEFINITION = "migration-test.operation";

    private final NamedParameterJdbcTemplate jdbc;

    AnalyticsAndImportantTracesIT(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @AfterEach
    void removeFixtures() {
        List<UUID> ids = List.of(WIDGET_ID, RULE_ID, TRACE_ID, OPERATION_ID, INVALID_ID);
        jdbc.update("DELETE FROM tc.operation_instance WHERE id IN (:ids)", Map.of("ids", ids));
        jdbc.update(
                "DELETE FROM tc.operation_projection_checkpoint WHERE definition_name = :definition",
                Map.of("definition", CHECKPOINT_DEFINITION));
        jdbc.update("DELETE FROM tc.operation_work_request WHERE trace_id IN (:ids)", Map.of("ids", ids));
        jdbc.update("DELETE FROM tc.important_trace WHERE trace_id IN (:ids)", Map.of("ids", ids));
        jdbc.update("DELETE FROM tc.important_rule WHERE id IN (:ids)", Map.of("ids", ids));
        jdbc.update("DELETE FROM tc.analytics_widget WHERE id IN (:ids)", Map.of("ids", ids));
        jdbc.update("DELETE FROM tc.important_resource WHERE resource_hash = :hash", Map.of("hash", RESOURCE_HASH));
    }

    @Test
    @DisplayName("все несекционированные таблицы имеют первичные ключи с логической идентичностью")
    void given_migratedSchema_when_primaryKeysInspected_then_logicalIdentityIsEnforced() {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT c.relname AS table_name, string_agg(a.attname, ',' ORDER BY k.ord) AS key_columns
                FROM pg_constraint con
                JOIN pg_class c ON c.oid = con.conrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                JOIN unnest(con.conkey) WITH ORDINALITY AS k(attnum, ord) ON true
                JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum = k.attnum
                WHERE n.nspname = 'tc' AND con.contype = 'p'
                  AND c.relname IN ('runtime_settings_revision', 'analytics_widget',
                                    'analytics_widget_criterion', 'important_rule', 'important_rule_criterion',
                                    'important_trace', 'important_trace_rule_match', 'important_span',
                                    'important_trace_attribute', 'important_resource', 'operation_instance',
                                    'operation_trace', 'operation_correlation', 'operation_projection_checkpoint',
                                    'operation_work_request')
                GROUP BY c.relname
                """, Map.of());

        Map<String, String> actual = rows.stream()
                .collect(Collectors.toMap(
                        row -> (String) row.get("table_name"), row -> (String) row.get("key_columns")));
        assertThat(actual)
                .containsExactlyInAnyOrderEntriesOf(Map.ofEntries(
                        entry("runtime_settings_revision", "singleton"),
                        entry("analytics_widget", "id"),
                        entry("analytics_widget_criterion", "widget_id,position"),
                        entry("important_rule", "id"),
                        entry("important_rule_criterion", "rule_id,position"),
                        entry("important_trace", "trace_id"),
                        entry("important_trace_rule_match", "trace_id,rule_id"),
                        entry("important_span", "trace_id,span_id"),
                        entry("important_trace_attribute", "key,value,trace_id,span_id,received_at"),
                        entry("important_resource", "resource_hash"),
                        entry("operation_instance", "id"),
                        entry("operation_trace", "operation_id,trace_id"),
                        entry("operation_correlation", "operation_id,key,value"),
                        entry("operation_projection_checkpoint", "definition_name"),
                        entry("operation_work_request", "trace_id")));
    }

    @Test
    @DisplayName("индексы покрывают очистку, поиск важных данных и связывание операций")
    void given_migratedSchema_when_indexesInspected_then_requiredAccessPathsExist() {
        assertThat(indexes("analytics_widget")).contains("analytics_widget_order_idx");
        assertThat(indexes("important_trace")).contains("important_trace_expiry_idx", "important_trace_received_idx");
        assertThat(indexes("important_trace_rule_match")).contains("important_trace_rule_match_rule_idx");
        assertThat(indexes("important_span"))
                .contains(
                        "important_span_span_id_idx",
                        "important_span_start_time_idx",
                        "important_span_trace_start_idx");
        assertThat(indexes("important_trace_attribute"))
                .contains("important_trace_attribute_lookup_idx", "important_trace_attribute_trace_idx");
        assertThat(indexes("operation_instance"))
                .contains("operation_instance_definition_time_idx", "operation_instance_time_idx");
        assertThat(indexes("operation_trace")).contains("operation_trace_trace_idx");
        assertThat(indexes("operation_correlation")).contains("operation_correlation_lookup_idx");
        assertThat(indexes("operation_work_request")).contains("operation_work_request_cleanup_idx");
    }

    @Test
    @DisplayName("work request не допускает нулевую request_version или processed_version выше запроса")
    void given_workRequest_when_versionsInvalid_then_constraintsRejectThem() {
        assertThatThrownBy(() -> jdbc.update("""
                        INSERT INTO tc.operation_work_request
                            (trace_id, request_version, processed_version, last_requested_at)
                        VALUES (:traceId, 0, NULL, :now)
                        """, Map.of("traceId", TRACE_ID, "now", CREATED)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                        INSERT INTO tc.operation_work_request
                            (trace_id, request_version, processed_version, last_requested_at)
                        VALUES (:traceId, 1, 2, :now)
                        """, Map.of("traceId", TRACE_ID, "now", CREATED)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("настройки проверяют сроки и критерии, а их удаление каскадно удаляет критерии")
    void given_settings_when_invalidRowsInsertedAndSettingsDeleted_then_constraintsAndCascadesWork() {
        assertThat(scalar(Long.class, "SELECT revision FROM tc.runtime_settings_revision WHERE singleton = true"))
                .isZero();
        assertThatThrownBy(() -> insertWidget(INVALID_ID, " ")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertRule(INVALID_ID, 0)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertRule(INVALID_ID, 31_536_001))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(
                        "INSERT INTO tc.runtime_settings_revision (singleton, revision) VALUES (false, :revision)",
                        Map.of("revision", 1)))
                .isInstanceOf(DataIntegrityViolationException.class);

        insertWidget(WIDGET_ID, "Traces");
        insertRule(RULE_ID, 31_536_000);
        insertWidgetCriterion(0);
        insertRuleCriterion(0);

        assertThatThrownBy(() -> insertWidgetCriterion(20)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertRuleCriterion(20)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                        INSERT INTO tc.analytics_widget_criterion (widget_id, position, key, value)
                        VALUES (:widgetId, 1, 'client_id', 'web')
                        """, Map.of("widgetId", WIDGET_ID)))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("DELETE FROM tc.analytics_widget WHERE id = :id", Map.of("id", WIDGET_ID));
        jdbc.update("DELETE FROM tc.important_rule WHERE id = :id", Map.of("id", RULE_ID));

        assertThat(scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.analytics_widget_criterion WHERE widget_id = :id",
                        Map.of("id", WIDGET_ID)))
                .isZero();
        assertThat(scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_rule_criterion WHERE rule_id = :id",
                        Map.of("id", RULE_ID)))
                .isZero();
    }

    @Test
    @DisplayName("PostgreSQL сохраняет виджет всех операций без определения и отклоняет пустое определение")
    void given_operationsWidget_when_definitionNullOrBlank_then_nullAcceptedAndBlankRejected() {
        jdbc.update("""
                INSERT INTO tc.analytics_widget
                    (id, name, metric_type, definition_name, group_by_key, position, enabled, version,
                     created_at, updated_at)
                VALUES (:id, 'All operations', 'OPERATIONS', NULL, NULL, 0, true, 1, :createdAt, :updatedAt)
                """, Map.of("id", WIDGET_ID, "createdAt", CREATED, "updatedAt", CREATED));

        assertThat(scalar(
                        Boolean.class,
                        "SELECT definition_name IS NULL FROM tc.analytics_widget WHERE id = :id",
                        Map.of("id", WIDGET_ID)))
                .isTrue();
        assertThatThrownBy(() -> jdbc.update("""
                        INSERT INTO tc.analytics_widget
                            (id, name, metric_type, definition_name, group_by_key, position, enabled, version,
                             created_at, updated_at)
                        VALUES (:id, 'Invalid operations', 'OPERATIONS', ' ', NULL, 0, true, 1,
                                :createdAt, :updatedAt)
                        """, Map.of("id", INVALID_ID, "createdAt", CREATED, "updatedAt", CREATED)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("важный трейс хранит снимок удалённого правила и каскадно удаляет все свои части")
    void given_importantTrace_when_ruleAndTraceDeleted_then_snapshotSurvivesRuleAndChildrenCascade() {
        insertRule(RULE_ID, 86_400);
        insertImportantTrace();
        jdbc.update("""
                INSERT INTO tc.important_resource (resource_hash, schema_url, attributes, last_seen_at)
                VALUES (:hash, NULL, '{}'::jsonb, :lastSeenAt)
                """, Map.of("hash", RESOURCE_HASH, "lastSeenAt", CREATED));
        jdbc.update(
                """
                INSERT INTO tc.important_trace_rule_match (trace_id, rule_id, rule_name, matched_at, expires_at)
                VALUES (:traceId, :ruleId, 'Важный клиент', :matchedAt, :expiresAt)
                """,
                Map.of(
                        "traceId", TRACE_ID,
                        "ruleId", RULE_ID,
                        "matchedAt", CREATED,
                        "expiresAt", CREATED.plusSeconds(86_400)));
        insertImportantSpan();
        jdbc.update(
                """
                INSERT INTO tc.important_trace_attribute
                    (received_at, start_time, span_id, trace_id, key, value)
                VALUES (:receivedAt, :startTime, :spanId, :traceId, 'client_id', 'web')
                """,
                Map.of(
                        "receivedAt", CREATED,
                        "startTime", CREATED,
                        "spanId", SPAN_ID,
                        "traceId", TRACE_ID));

        assertThatThrownBy(this::insertImportantSpan).isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("DELETE FROM tc.important_rule WHERE id = :id", Map.of("id", RULE_ID));
        assertThat(scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace_rule_match WHERE trace_id = :traceId",
                        Map.of("traceId", TRACE_ID)))
                .isOne();
        assertThat(scalar(
                        String.class,
                        "SELECT rule_name FROM tc.important_trace_rule_match WHERE trace_id = :traceId AND rule_id = :ruleId",
                        Map.of("traceId", TRACE_ID, "ruleId", RULE_ID)))
                .isEqualTo("Важный клиент");

        jdbc.update("DELETE FROM tc.important_trace WHERE trace_id = :traceId", Map.of("traceId", TRACE_ID));

        assertThat(scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace_rule_match WHERE trace_id = :traceId",
                        Map.of("traceId", TRACE_ID)))
                .isZero();
        assertThat(scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_span WHERE trace_id = :traceId",
                        Map.of("traceId", TRACE_ID)))
                .isZero();
        assertThat(scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace_attribute WHERE trace_id = :traceId",
                        Map.of("traceId", TRACE_ID)))
                .isZero();
        assertThat(scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_resource WHERE resource_hash = :hash",
                        Map.of("hash", RESOURCE_HASH)))
                .as("разделяемый ресурс удаляется отдельной очисткой")
                .isOne();
    }

    @Test
    @DisplayName("проекция операций не ссылается на срок жизни трейсов и каскадно удаляет свои связи")
    void given_operationProjection_when_operationDeleted_then_membershipAndCorrelationsCascade() {
        jdbc.update(
                """
                INSERT INTO tc.operation_instance
                    (id, definition_name, primary_values, started_at, ended_at, has_errors, truncated, updated_at)
                VALUES (:id, 'idp.login', '["user-000"]'::jsonb, :startedAt, :endedAt, false, false, :updatedAt)
                """,
                Map.of(
                        "id",
                        OPERATION_ID,
                        "startedAt",
                        CREATED,
                        "endedAt",
                        CREATED.plusSeconds(2),
                        "updatedAt",
                        CREATED.plusSeconds(2)));
        jdbc.update("""
                INSERT INTO tc.operation_trace
                    (operation_id, trace_id, trace_started_at, has_errors, is_important)
                VALUES (:operationId, :traceId, :startedAt, false, true)
                """, Map.of("operationId", OPERATION_ID, "traceId", TRACE_ID, "startedAt", CREATED));
        jdbc.update("""
                INSERT INTO tc.operation_correlation (operation_id, definition_name, key, value)
                VALUES (:operationId, 'idp.login', 'user_id', 'user-000')
                """, Map.of("operationId", OPERATION_ID));
        jdbc.update("""
                INSERT INTO tc.operation_projection_checkpoint
                    (definition_name, definition_fingerprint, last_received_at, last_trace_id, projected_at)
                VALUES (:definition, 'fingerprint', NULL, NULL, :projectedAt)
                """, Map.of("definition", CHECKPOINT_DEFINITION, "projectedAt", CREATED));

        assertThatThrownBy(() -> jdbc.update(
                        """
                        INSERT INTO tc.operation_projection_checkpoint
                            (definition_name, definition_fingerprint, last_received_at, last_trace_id, projected_at)
                        VALUES (:definition, 'fingerprint', :receivedAt, NULL, :projectedAt)
                        """,
                        Map.of(
                                "definition", "migration-test.invalid",
                                "receivedAt", CREATED,
                                "projectedAt", CREATED)))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("DELETE FROM tc.operation_instance WHERE id = :id", Map.of("id", OPERATION_ID));

        assertThat(scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.operation_trace WHERE operation_id = :id",
                        Map.of("id", OPERATION_ID)))
                .isZero();
        assertThat(scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.operation_correlation WHERE operation_id = :id",
                        Map.of("id", OPERATION_ID)))
                .isZero();
    }

    private List<String> indexes(String table) {
        return jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'tc' AND tablename = :table",
                Map.of("table", table),
                String.class);
    }

    private void insertWidget(UUID id, String name) {
        jdbc.update("""
                INSERT INTO tc.analytics_widget
                    (id, name, metric_type, definition_name, group_by_key, position, enabled, version,
                     created_at, updated_at)
                VALUES (:id, :name, 'TRACES', NULL, NULL, 0, true, 1, :createdAt, :updatedAt)
                """, Map.of("id", id, "name", name, "createdAt", CREATED, "updatedAt", CREATED));
    }

    private void insertRule(UUID id, long retentionSeconds) {
        jdbc.update(
                """
                INSERT INTO tc.important_rule
                    (id, name, retention_seconds, enabled, version, created_at, updated_at)
                VALUES (:id, 'Важный клиент', :retentionSeconds, true, 1, :createdAt, :updatedAt)
                """,
                Map.of(
                        "id", id,
                        "retentionSeconds", retentionSeconds,
                        "createdAt", CREATED,
                        "updatedAt", CREATED));
    }

    private void insertWidgetCriterion(int position) {
        jdbc.update("""
                INSERT INTO tc.analytics_widget_criterion (widget_id, position, key, value)
                VALUES (:widgetId, :position, 'client_id', 'web')
                """, Map.of("widgetId", WIDGET_ID, "position", position));
    }

    private void insertRuleCriterion(int position) {
        jdbc.update("""
                INSERT INTO tc.important_rule_criterion (rule_id, position, key, value)
                VALUES (:ruleId, :position, 'client_id', 'web')
                """, Map.of("ruleId", RULE_ID, "position", position));
    }

    private void insertImportantTrace() {
        jdbc.update(
                """
                INSERT INTO tc.important_trace
                    (trace_id, first_received_at, last_received_at, expires_at, has_errors, created_at, updated_at)
                VALUES (:traceId, :firstReceivedAt, :lastReceivedAt, :expiresAt, false, :createdAt, :updatedAt)
                """,
                new MapSqlParameterSource()
                        .addValue("traceId", TRACE_ID)
                        .addValue("firstReceivedAt", CREATED)
                        .addValue("lastReceivedAt", CREATED)
                        .addValue("expiresAt", CREATED.plusSeconds(86_400))
                        .addValue("createdAt", CREATED)
                        .addValue("updatedAt", CREATED));
    }

    private void insertImportantSpan() {
        jdbc.update(
                """
                INSERT INTO tc.important_span
                    (received_at, start_time, span_id, duration_ns, parent_span_id, resource_hash, trace_id,
                     flags, kind, status_code, service_name, name, scope_name)
                VALUES (:receivedAt, :startTime, :spanId, 1000, NULL, :resourceHash, :traceId,
                        1, 0, 0, 'account-service', 'login', 'test')
                """,
                new MapSqlParameterSource()
                        .addValue("receivedAt", CREATED)
                        .addValue("startTime", CREATED)
                        .addValue("spanId", SPAN_ID)
                        .addValue("resourceHash", RESOURCE_HASH)
                        .addValue("traceId", TRACE_ID));
    }

    private <T> T scalar(Class<T> type, String sql) {
        return scalar(type, sql, Map.of());
    }

    private <T> T scalar(Class<T> type, String sql, Map<String, ?> parameters) {
        return Objects.requireNonNull(jdbc.queryForObject(sql, parameters, type), "Scalar query returned null");
    }
}
