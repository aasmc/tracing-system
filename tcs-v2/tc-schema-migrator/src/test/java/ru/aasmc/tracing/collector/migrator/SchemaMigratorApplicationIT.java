package ru.aasmc.tracing.collector.migrator;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

@MigratorIT
class SchemaMigratorApplicationIT {

    private final SpringLiquibase liquibase;
    private final NamedParameterJdbcTemplate jdbc;

    SchemaMigratorApplicationIT(SpringLiquibase liquibase, NamedParameterJdbcTemplate jdbc) {
        this.liquibase = liquibase;
        this.jdbc = jdbc;
    }

    @Test
    @DisplayName("мигратор применяет главный чейнджлог в схеме tc, входя как tc_migrator и действуя как tc_owner")
    void given_productionConfiguration_when_contextStarts_then_liquibaseRanAsOwner() {
        assertThat(liquibase.getChangeLog()).isEqualTo("classpath:db/changelog/db.changelog-master.yaml");
        assertThat(liquibase.getDefaultSchema()).isEqualTo("tc");
        assertThat(liquibase.getLiquibaseSchema()).isEqualTo("tc");
        assertThat(jdbc.queryForObject("SELECT session_user", Map.of(), String.class))
                .isEqualTo("tc_migrator");
        assertThat(jdbc.queryForObject("SELECT current_user", Map.of(), String.class))
                .isEqualTo("tc_owner");
    }
}
