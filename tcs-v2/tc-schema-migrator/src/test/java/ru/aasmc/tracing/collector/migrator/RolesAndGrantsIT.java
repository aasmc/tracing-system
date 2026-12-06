package ru.aasmc.tracing.collector.migrator;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.testinfra.JdbcProbe;

/** Права схемы tc: роли получают только операции своих потоков, а PUBLIC не получает ничего. */
@MigratorIT
class RolesAndGrantsIT {

    private static final List<String> TABLES = List.of(
            "resource",
            "span",
            "trace_attribute",
            "data_partition",
            "runtime_settings_revision",
            "analytics_widget",
            "analytics_widget_criterion",
            "important_rule",
            "important_rule_criterion",
            "important_trace",
            "important_trace_rule_match",
            "important_span",
            "important_trace_attribute",
            "important_resource",
            "operation_instance",
            "operation_trace",
            "operation_correlation",
            "operation_projection_checkpoint",
            "operation_work_request");
    private static final List<String> IMPORTANT_TABLES = List.of(
            "important_trace",
            "important_trace_rule_match",
            "important_span",
            "important_trace_attribute",
            "important_resource");
    private static final List<String> SETTINGS_TABLES =
            List.of("analytics_widget", "analytics_widget_criterion", "important_rule", "important_rule_criterion");
    private static final List<String> OPERATION_TABLES = List.of(
            "operation_instance",
            "operation_trace",
            "operation_correlation",
            "operation_projection_checkpoint",
            "operation_work_request");
    private static final List<String> DML = List.of("SELECT", "INSERT", "UPDATE", "DELETE");
    private static final String ENSURE = "tc.ensure_partitions(timestamptz,timestamptz,interval)";
    private static final String DROP = "tc.drop_partitions_ending_before(timestamptz,interval)";
    private static final String DELETE_RESOURCES = "tc.delete_resources_last_seen_before(timestamptz)";
    private static final String ANALYZE = "tc.analyze_data_tables()";

    private final JdbcProbe probe = JdbcProbe.superuser();

    @Test
    @DisplayName("ingester читает правила и живые данные, владеет важным хранилищем, но не меняет обычные строки")
    void given_migratedSchema_when_checkingIngester_then_backfillAndImportantStorageGrantsOnly() {
        assertSchemaExists();

        assertThat(hasTablePrivilege("tc_ingester", "tc.span", "INSERT")).isTrue();
        assertThat(hasTablePrivilege("tc_ingester", "tc.span", "SELECT")).isTrue();
        assertThat(hasTablePrivilege("tc_ingester", "tc.trace_attribute", "INSERT"))
                .isTrue();
        assertThat(hasTablePrivilege("tc_ingester", "tc.trace_attribute", "SELECT"))
                .isTrue();
        assertThat(hasTablePrivilege("tc_ingester", "tc.resource", "INSERT")).isTrue();
        assertThat(hasTablePrivilege("tc_ingester", "tc.resource", "SELECT")).isTrue();
        assertThat(probe.scalar(
                        Boolean.class,
                        "SELECT has_column_privilege('tc_ingester', 'tc.resource', 'last_seen_at', 'UPDATE')"))
                .isTrue();
        assertThat(hasTablePrivilege("tc_ingester", "tc.data_partition", "SELECT"))
                .isTrue();
        assertThat(hasTablePrivilege("tc_ingester", "tc.runtime_settings_revision", "SELECT"))
                .isTrue();
        for (String table : List.of("important_rule", "important_rule_criterion")) {
            assertThat(hasTablePrivilege("tc_ingester", "tc." + table, "SELECT"))
                    .as("tc_ingester reads %s", table)
                    .isTrue();
            assertThat(hasTablePrivilege("tc_ingester", "tc." + table, "UPDATE"))
                    .as("tc_ingester must not change %s", table)
                    .isFalse();
        }
        for (String table : IMPORTANT_TABLES) {
            for (String privilege : DML) {
                assertThat(hasTablePrivilege("tc_ingester", "tc." + table, privilege))
                        .as("tc_ingester has %s on %s", privilege, table)
                        .isTrue();
            }
        }
        assertThat(hasSchemaPrivilege("tc_ingester")).isTrue();
        for (String function : List.of(ENSURE, DROP, DELETE_RESOURCES, ANALYZE)) {
            assertThat(hasFunctionPrivilege("tc_ingester", function))
                    .as("tc_ingester may execute %s", function)
                    .isTrue();
        }

        assertThat(hasTablePrivilege("tc_ingester", "tc.span", "UPDATE")).isFalse();
        assertThat(hasTablePrivilege("tc_ingester", "tc.span", "DELETE")).isFalse();
        assertThat(hasTablePrivilege("tc_ingester", "tc.trace_attribute", "UPDATE"))
                .isFalse();
        assertThat(hasTablePrivilege("tc_ingester", "tc.resource", "DELETE")).isFalse();
        assertThat(hasTablePrivilege("tc_ingester", "tc.runtime_settings_revision", "UPDATE"))
                .isFalse();
        assertThat(hasTablePrivilege("tc_ingester", "tc.analytics_widget", "SELECT"))
                .isFalse();
        assertThat(hasTablePrivilege("tc_ingester", "tc.operation_instance", "SELECT"))
                .isFalse();
        assertThat(hasTablePrivilege("tc_ingester", "tc.operation_work_request", "INSERT"))
                .isTrue();
        assertThat(hasTablePrivilege("tc_ingester", "tc.operation_work_request", "UPDATE"))
                .isTrue();
        assertThat(hasTablePrivilege("tc_ingester", "tc.operation_work_request", "SELECT"))
                .isTrue();
        assertThat(hasTablePrivilege("tc_ingester", "tc.operation_work_request", "DELETE"))
                .isFalse();
        assertThat(probe.scalar(Boolean.class, "SELECT pg_has_role('tc_ingester', 'tc_owner', 'MEMBER')"))
                .isFalse();
        assertThat(probe.tableOwner("tc", "span")).isEqualTo("tc_owner");
    }

    @Test
    @DisplayName("query читает все данные, меняет только настройки и проекцию, а PUBLIC не имеет прав")
    void given_migratedSchema_when_checkingQueryAndPublic_then_leastPrivilegesAndNothingPublic() {
        assertSchemaExists();

        for (String table : TABLES) {
            assertThat(hasTablePrivilege("tc_query", "tc." + table, "SELECT"))
                    .as("tc_query may select tc.%s", table)
                    .isTrue();
        }
        assertThat(hasSchemaPrivilege("tc_query")).isTrue();
        assertThat(hasTablePrivilege("tc_query", "tc.runtime_settings_revision", "UPDATE"))
                .isTrue();
        assertThat(hasTablePrivilege("tc_query", "tc.runtime_settings_revision", "INSERT"))
                .isFalse();
        assertThat(hasTablePrivilege("tc_query", "tc.runtime_settings_revision", "DELETE"))
                .isFalse();
        for (String table : SETTINGS_TABLES) {
            for (String privilege : DML) {
                assertThat(hasTablePrivilege("tc_query", "tc." + table, privilege))
                        .as("tc_query has %s on setting %s", privilege, table)
                        .isTrue();
            }
        }
        for (String table : OPERATION_TABLES) {
            for (String privilege : DML) {
                assertThat(hasTablePrivilege("tc_query", "tc." + table, privilege))
                        .as("tc_query has %s on projection %s", privilege, table)
                        .isTrue();
            }
        }
        for (String table : IMPORTANT_TABLES) {
            for (String privilege : List.of("INSERT", "UPDATE", "DELETE")) {
                assertThat(hasTablePrivilege("tc_query", "tc." + table, privilege))
                        .as("tc_query must not have %s on important %s", privilege, table)
                        .isFalse();
            }
        }
        assertThat(hasTablePrivilege("tc_query", "tc.span", "INSERT")).isFalse();
        assertThat(hasTablePrivilege("tc_query", "tc.span", "UPDATE")).isFalse();
        assertThat(hasTablePrivilege("tc_query", "tc.span", "DELETE")).isFalse();
        assertThat(hasTablePrivilege("tc_query", "tc.trace_attribute", "INSERT"))
                .isFalse();
        assertThat(hasTablePrivilege("tc_query", "tc.resource", "UPDATE")).isFalse();
        assertThat(hasFunctionPrivilege("tc_query", ENSURE)).isFalse();
        assertThat(probe.scalar(Boolean.class, "SELECT pg_has_role('tc_query', 'tc_owner', 'MEMBER')"))
                .isFalse();

        assertThat(probe.scalar(Long.class, """
                        SELECT count(*) FROM information_schema.role_table_grants
                        WHERE grantee = 'PUBLIC' AND table_schema = 'tc'
                        """)).isZero();
        assertThat(probe.scalar(Long.class, """
                        SELECT count(*) FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
                        WHERE n.nspname = 'tc' AND p.prokind = 'f'
                        AND (p.proacl IS NULL OR EXISTS
                             (SELECT 1 FROM unnest(p.proacl) AS acl WHERE acl::text LIKE '=%'))
                        """))
                .as("no function of schema tc is executable by PUBLIC")
                .isZero();
    }

    private void assertSchemaExists() {
        assertThat(probe.scalar(Long.class, """
                        SELECT count(*) FROM pg_tables WHERE schemaname = 'tc' AND tablename IN
                               ('resource', 'span', 'trace_attribute', 'data_partition', 'runtime_settings_revision',
                                'analytics_widget', 'analytics_widget_criterion', 'important_rule',
                                'important_rule_criterion', 'important_trace', 'important_trace_rule_match',
                                'important_span', 'important_trace_attribute', 'important_resource',
                                'operation_instance', 'operation_trace', 'operation_correlation',
                                'operation_projection_checkpoint', 'operation_work_request')
                        """))
                .as("the v2 data and projection tables exist")
                .isEqualTo(19);
        assertThat(probe.scalar(Long.class, """
                        SELECT count(*) FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
                        WHERE n.nspname = 'tc' AND p.proname IN ('ensure_partitions',
                              'drop_partitions_ending_before', 'delete_resources_last_seen_before',
                              'analyze_data_tables')
                        """))
                .as("the four partition functions exist")
                .isEqualTo(4);
    }

    private boolean hasTablePrivilege(String role, String table, String privilege) {
        return probe.scalar(
                Boolean.class,
                "SELECT has_table_privilege(:role, :table, :privilege)",
                Map.of("role", role, "table", table, "privilege", privilege));
    }

    private boolean hasFunctionPrivilege(String role, String function) {
        return probe.scalar(
                Boolean.class,
                "SELECT has_function_privilege(:role, :function, 'EXECUTE')",
                Map.of("role", role, "function", function));
    }

    private boolean hasSchemaPrivilege(String role) {
        return probe.scalar(Boolean.class, "SELECT has_schema_privilege(:role, 'tc', 'USAGE')", Map.of("role", role));
    }
}
