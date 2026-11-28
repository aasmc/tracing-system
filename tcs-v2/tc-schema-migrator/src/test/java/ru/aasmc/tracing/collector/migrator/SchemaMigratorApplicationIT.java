package ru.aasmc.tracing.collector.migrator;

import static org.assertj.core.api.Assertions.assertThat;

import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@MigratorIT
class SchemaMigratorApplicationIT {

    @Autowired
    SpringLiquibase liquibase;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    @DisplayName("the migrator runs the master changelog in schema tc, logged in as tc_migrator acting as tc_owner")
    void given_productionConfiguration_when_contextStarts_then_liquibaseRanAsOwner() {
        assertThat(liquibase.getChangeLog()).isEqualTo("classpath:db/changelog/db.changelog-master.yaml");
        assertThat(liquibase.getDefaultSchema()).isEqualTo("tc");
        assertThat(liquibase.getLiquibaseSchema()).isEqualTo("tc");
        assertThat(jdbc.queryForObject("SELECT session_user", String.class)).isEqualTo("tc_migrator");
        assertThat(jdbc.queryForObject("SELECT current_user", String.class)).isEqualTo("tc_owner");
    }
}
