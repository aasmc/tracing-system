package ru.aasmc.tracing.testinfra;

import org.opensearch.testcontainers.OpenSearchContainer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Подключает контекст приложения к контейнерам на всю JVM из {@link TcContainers}.
 *
 * <p>Сервисные подключения PostgreSQL и Kafka регистрируются, только когда в classpath модуля есть
 * соответствующий модуль Spring Boot ({@code spring-boot-jdbc}, {@code spring-boot-kafka}); иначе
 * {@code @ServiceConnection} завершился бы ошибкой, потому что фабрика connection-details не существует
 * (например, у {@code tc-query-api} нет Kafka).
 *
 * <p>Бины контейнеров не имеют метода уничтожения: контейнеры переживают любой отдельный контекст и разделяются
 * всеми кэшированными контекстами JVM. OpenSearch регистрируется по наличию client API, а его TCS-свойства
 * передаются заранее через OpenSearchTestContextInitializer, без Spring Data auto-configuration и второго
 * client bean.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({
    TcContainersConfiguration.Postgres.class,
    TcContainersConfiguration.Kafka.class,
    TcContainersConfiguration.OpenSearch.class
})
public class TcContainersConfiguration {

    /**
     * Устанавливается в {@code false} модулями, чей контекст должен входить под конкретной ролью, а не под
     * суперпользователем контейнера ({@code tc-schema-migrator} входит как {@code tc_migrator}); они регистрируют
     * {@code spring.datasource.*} самостоятельно. Контейнер всё равно стартует и мигрируется.
     */
    public static final String POSTGRES_SERVICE_CONNECTION_PROPERTY = "tc.test.postgres.service-connection";

    @TestConfiguration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails")
    @ConditionalOnProperty(name = POSTGRES_SERVICE_CONNECTION_PROPERTY, havingValue = "true", matchIfMissing = true)
    static class Postgres {

        @Bean(destroyMethod = "")
        @ServiceConnection
        PostgreSQLContainer tcPostgres() {
            return TcContainers.postgres();
        }
    }

    /** Регистрирует контейнер OpenSearch только в модулях, где доступен соответствующий client API. */
    @TestConfiguration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.opensearch.client.opensearch.OpenSearchClient")
    static class OpenSearch {

        /**
         * Публикует singleton контейнер в тестовый контекст без destroy-метода, сохраняя его между context cache.
         *
         * @return контейнер из TcContainers, не новый экземпляр для данного контекста
         */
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
