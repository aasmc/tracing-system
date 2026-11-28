package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.kafka.clients.admin.AdminClientConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import ru.aasmc.tracing.testinfra.TcContainers;

@IngesterIT
class IngesterApplicationIT {

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    KafkaAdmin kafkaAdmin;

    @Test
    @DisplayName("the application starts with its production configuration and reaches PostgreSQL and Kafka")
    void given_productionConfiguration_when_contextStarts_then_databaseAndKafkaConnected() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class))
                .isEqualTo(TcContainers.DATABASE);
        assertThat(kafkaAdmin.getConfigurationProperties().get(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG))
                .asString()
                .contains(TcContainers.kafka().getBootstrapServers().replace("PLAINTEXT://", ""));
    }
}
