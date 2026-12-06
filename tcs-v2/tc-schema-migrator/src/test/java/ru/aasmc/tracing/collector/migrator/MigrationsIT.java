package ru.aasmc.tracing.collector.migrator;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.aasmc.tracing.testinfra.JdbcProbe;

/**
 * Чейнджлог v2 против пустой схемы: таблицы данных и настроек, важное хранилище, проекция операций, функции партиций
 * и чейнджсет прав, а также повторный запуск, который ничего не меняет.
 */
@MigratorIT
class MigrationsIT {

    private final SpringLiquibase liquibase;
    private final NamedParameterJdbcTemplate jdbc;

    MigrationsIT(SpringLiquibase liquibase, NamedParameterJdbcTemplate jdbc) {
        this.liquibase = liquibase;
        this.jdbc = jdbc;
    }

    @Test
    @DisplayName("чейнджлог создаёт таблицы данных, настроек, важного хранилища и функции партиций")
    void given_emptySchema_when_migratorRan_then_tablesAndFunctionsExist() {
        List<String> tables = jdbc.queryForList("""
                SELECT tablename FROM pg_tables WHERE schemaname = 'tc' AND tablename IN
                       ('resource', 'span', 'trace_attribute', 'data_partition', 'runtime_settings_revision',
                        'analytics_widget', 'analytics_widget_criterion', 'important_rule',
                        'important_rule_criterion', 'important_trace', 'important_trace_rule_match',
                        'important_span', 'important_trace_attribute', 'important_resource', 'operation_instance',
                        'operation_trace', 'operation_correlation', 'operation_projection_checkpoint',
                        'operation_work_request')
                """, Map.of(), String.class);
        assertThat(tables)
                .containsExactlyInAnyOrder(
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

        List<String> functions = jdbc.queryForList("""
                SELECT p.proname FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
                WHERE n.nspname = 'tc' AND p.proname IN ('ensure_partitions',
                      'drop_partitions_ending_before', 'delete_resources_last_seen_before',
                      'analyze_data_tables')
                """, Map.of(), String.class);
        assertThat(functions)
                .containsExactlyInAnyOrder(
                        "ensure_partitions",
                        "drop_partitions_ending_before",
                        "delete_resources_last_seen_before",
                        "analyze_data_tables");
    }

    @Test
    @DisplayName("повторный запуск мигратора ничего не применяет, а чейнджсет прав записан")
    void given_appliedChangelog_when_migratorRunsAgain_then_noOp() throws Exception {
        List<String> before = appliedChangesets();

        liquibase.afterPropertiesSet();

        assertThat(appliedChangesets()).isEqualTo(before);
        assertThat(before).contains("900-01-grants");
    }

    private List<String> appliedChangesets() {
        return jdbc.queryForList("SELECT id FROM tc.databasechangelog ORDER BY orderexecuted", Map.of(), String.class);
    }

    @Test
    @DisplayName("после миграции первые партиции существуют и покрывают текущий момент")
    void given_migratorRan_when_checkingPartitions_then_firstPartitionsCoverNow() {
        for (String parent : List.of("span", "trace_attribute")) {
            List<JdbcProbe.Partition> partitions = JdbcProbe.superuser().partitions(parent);
            assertThat(partitions).as("partitions of %s", parent).isNotEmpty();
            assertThat(partitions.getFirst().lowerBound()).isBefore(Instant.now());
            assertThat(partitions.getLast().upperBound()).isAfter(Instant.now());
        }
    }
}
