package ru.aasmc.tracing.collector.migrator;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.testinfra.JdbcProbe;

/**
 * Права схемы tc: ingester пишет и вызывает функции партиций, но никогда не читает спаны; роль запросов только
 * читает; PUBLIC не может ничего.
 */
@MigratorIT
class RolesAndGrantsIT {

    private static final String[] TABLES = {"resource", "span", "trace_attribute", "data_partition"};
    private static final String ENSURE = "tc.ensure_partitions(timestamptz,timestamptz,interval)";
    private static final String DROP = "tc.drop_partitions_ending_before(timestamptz,interval)";
    private static final String DELETE_RESOURCES = "tc.delete_resources_last_seen_before(timestamptz)";
    private static final String ANALYZE = "tc.analyze_data_tables()";

    private final JdbcProbe probe = JdbcProbe.superuser();

    @Test
    @DisplayName("ingester может вставлять данные и вызывать четыре функции, но не читать спаны и не удалять ресурсы")
    void given_migratedSchema_when_checkingIngester_then_writeAndFunctionGrantsOnly() {
        assertSchemaExists();

        assertThat(hasTablePrivilege("tc_ingester", "tc.span", "INSERT")).isTrue();
        assertThat(hasTablePrivilege("tc_ingester", "tc.trace_attribute", "INSERT"))
                .isTrue();
        assertThat(hasTablePrivilege("tc_ingester", "tc.resource", "INSERT")).isTrue();
        assertThat(hasTablePrivilege("tc_ingester", "tc.resource", "SELECT")).isTrue();
        assertThat(probe.scalar(
                        Boolean.class,
                        "SELECT has_column_privilege('tc_ingester', 'tc.resource', 'last_seen_at', 'UPDATE')"))
                .isTrue();
        assertThat(hasTablePrivilege("tc_ingester", "tc.data_partition", "SELECT"))
                .isTrue();
        assertThat(hasSchemaPrivilege("tc_ingester")).isTrue();
        for (String function : new String[] {ENSURE, DROP, DELETE_RESOURCES, ANALYZE}) {
            assertThat(hasFunctionPrivilege("tc_ingester", function))
                    .as("tc_ingester may execute %s", function)
                    .isTrue();
        }

        assertThat(hasTablePrivilege("tc_ingester", "tc.span", "SELECT")).isFalse();
        assertThat(hasTablePrivilege("tc_ingester", "tc.trace_attribute", "SELECT"))
                .isFalse();
        assertThat(hasTablePrivilege("tc_ingester", "tc.resource", "DELETE")).isFalse();
        assertThat(probe.scalar(Boolean.class, "SELECT pg_has_role('tc_ingester', 'tc_owner', 'MEMBER')"))
                .isFalse();
        assertThat(probe.tableOwner("tc", "span")).isEqualTo("tc_owner");
    }

    @Test
    @DisplayName("роль запросов может только читать, а у PUBLIC нет прав на таблицы и функции вовсе")
    void given_migratedSchema_when_checkingQueryAndPublic_then_readOnlyAndNothingPublic() {
        assertSchemaExists();

        for (String table : TABLES) {
            assertThat(hasTablePrivilege("tc_query", "tc." + table, "SELECT"))
                    .as("tc_query may select tc.%s", table)
                    .isTrue();
        }
        assertThat(hasSchemaPrivilege("tc_query")).isTrue();
        assertThat(hasTablePrivilege("tc_query", "tc.span", "INSERT")).isFalse();
        assertThat(hasTablePrivilege("tc_query", "tc.resource", "UPDATE")).isFalse();
        assertThat(hasFunctionPrivilege("tc_query", ENSURE)).isFalse();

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
                               ('resource', 'span', 'trace_attribute', 'data_partition')
                        """)).as("the v2 data tables exist").isEqualTo(4);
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
