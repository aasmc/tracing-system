package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.aasmc.tracing.testinfra.TcContainers;

@QueryApiIT
class QueryApiApplicationIT {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    @DisplayName("the application starts with its production configuration and reaches PostgreSQL")
    void given_productionConfiguration_when_contextStarts_then_databaseConnected() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class))
                .isEqualTo(TcContainers.DATABASE);
    }
}
