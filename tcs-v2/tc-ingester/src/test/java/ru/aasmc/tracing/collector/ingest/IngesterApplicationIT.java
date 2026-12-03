package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.kafka.clients.admin.AdminClientConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import ru.aasmc.tracing.testinfra.TcContainers;

@IngesterIT
class IngesterApplicationIT {

    private final NamedParameterJdbcTemplate jdbc;
    private final KafkaAdmin kafkaAdmin;

    IngesterApplicationIT(NamedParameterJdbcTemplate jdbc, KafkaAdmin kafkaAdmin) {
        this.jdbc = jdbc;
        this.kafkaAdmin = kafkaAdmin;
    }

    @Test
    @DisplayName("приложение стартует с боевой конфигурацией и достаёт до PostgreSQL и Kafka")
    void given_productionConfiguration_when_contextStarts_then_databaseAndKafkaConnected() {
        assertThat(jdbc.queryForObject("SELECT current_database()", java.util.Map.of(), String.class))
                .isEqualTo(TcContainers.DATABASE);
        assertThat(kafkaAdmin.getConfigurationProperties().get(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG))
                .asString()
                .contains(TcContainers.kafka().getBootstrapServers().replace("PLAINTEXT://", ""));
    }
}
