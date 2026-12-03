package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.aasmc.tracing.testinfra.TcContainers;

@QueryApiIT
class QueryApiApplicationIT {

    private final NamedParameterJdbcTemplate jdbc;

    QueryApiApplicationIT(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Test
    @DisplayName("приложение стартует с боевой конфигурацией и подключается к PostgreSQL")
    void given_productionConfiguration_when_contextStarts_then_databaseConnected() {
        assertThat(jdbc.queryForObject("SELECT current_database()", java.util.Map.of(), String.class))
                .isEqualTo(TcContainers.DATABASE);
    }
}
