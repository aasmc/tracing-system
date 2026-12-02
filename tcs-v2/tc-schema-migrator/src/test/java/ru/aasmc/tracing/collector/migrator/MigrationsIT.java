package ru.aasmc.tracing.collector.migrator;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.aasmc.tracing.testinfra.JdbcProbe;

/**
 * Чейнджлог v2 против пустой схемы: таблицы данных, функции партиций и чейнджсет прав, а также повторный запуск,
 * который ничего не меняет.
 */
@MigratorIT
class MigrationsIT {

    private final SpringLiquibase liquibase;
    private final JdbcTemplate jdbc;

    @Autowired
    MigrationsIT(SpringLiquibase liquibase, JdbcTemplate jdbc) {
        this.liquibase = liquibase;
        this.jdbc = jdbc;
    }

    @Test
    @DisplayName("the changelog creates the data tables and the partition functions in schema tc")
    void given_emptySchema_when_migratorRan_then_tablesAndFunctionsExist() {
        List<String> tables = jdbc.queryForList(
                "SELECT tablename FROM pg_tables WHERE schemaname = 'tc' AND tablename IN"
                        + " ('resource', 'span', 'trace_attribute', 'data_partition')",
                String.class);
        assertThat(tables).containsExactlyInAnyOrder("resource", "span", "trace_attribute", "data_partition");

        List<String> functions = jdbc.queryForList(
                "SELECT p.proname FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace"
                        + " WHERE n.nspname = 'tc' AND p.proname IN ('ensure_partitions',"
                        + " 'drop_partitions_ending_before', 'delete_resources_last_seen_before',"
                        + " 'analyze_data_tables')",
                String.class);
        assertThat(functions)
                .containsExactlyInAnyOrder(
                        "ensure_partitions",
                        "drop_partitions_ending_before",
                        "delete_resources_last_seen_before",
                        "analyze_data_tables");
    }

    @Test
    @DisplayName("running the migrator again applies nothing new, and the grants changeset is recorded")
    void given_appliedChangelog_when_migratorRunsAgain_then_noOp() throws Exception {
        List<String> before = appliedChangesets();

        liquibase.afterPropertiesSet();

        assertThat(appliedChangesets()).isEqualTo(before);
        assertThat(before).contains("900-01-grants");
    }

    private List<String> appliedChangesets() {
        return jdbc.queryForList("SELECT id FROM tc.databasechangelog ORDER BY orderexecuted", String.class);
    }

    @Test
    @DisplayName("after the migration the first partitions exist and cover the current time")
    void given_migratorRan_when_checkingPartitions_then_firstPartitionsCoverNow() {
        for (String parent : List.of("span", "trace_attribute")) {
            List<JdbcProbe.Partition> partitions = JdbcProbe.superuser().partitions(parent);
            assertThat(partitions).as("partitions of %s", parent).isNotEmpty();
            assertThat(partitions.getFirst().lowerBound()).isBefore(Instant.now());
            assertThat(partitions.getLast().upperBound()).isAfter(Instant.now());
        }
    }
}
