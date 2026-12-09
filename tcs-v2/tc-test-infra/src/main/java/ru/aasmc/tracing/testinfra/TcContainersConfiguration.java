package ru.aasmc.tracing.testinfra;

import org.opensearch.testcontainers.OpenSearchContainer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Подключает контекст приложения к Kafka/OpenSearch контейнерам на всю JVM из {@link TcContainers}.
 * OpenSearch client properties передаются через OpenSearchTestContextInitializer; JDBC service connections нет.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({TcContainersConfiguration.Kafka.class, TcContainersConfiguration.OpenSearch.class})
public class TcContainersConfiguration {

    /** Регистрирует контейнер OpenSearch только в модулях, где доступен соответствующий client API. */
    @TestConfiguration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.opensearch.client.opensearch.OpenSearchClient")
    static class OpenSearch {

        /** Публикует singleton контейнер без destroy-метода, сохраняя его между context cache. */
        @Bean(destroyMethod = "")
        OpenSearchContainer<?> tcOpenSearch() {
            return TcContainers.openSearch();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails")
    static class Kafka {

        @Bean(destroyMethod = "")
        @ServiceConnection
        KafkaContainer tcKafka() {
            return TcContainers.kafka();
        }
    }
}
