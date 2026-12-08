package ru.aasmc.tracing.collector.opensearch.migrator;

import java.time.Clock;
import java.time.Duration;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.aasmc.tracing.collector.opensearch.OpenSearchClientConfiguration;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;

/**
 * Короткоживущее Boot-задание начальной инициализации схемы OpenSearch. Контекст сначала полностью создаётся, затем
 * main вызывает provisioner один раз и закрывает контекст вместе с transport в try-with-resources. Исключение
 * provisioning не подавляется: процесс возвращает nonzero exit code, но resources освобождаются и на failure path.
 * DataSource auto-configuration отключён: модуль схемы не открывает JDBC-соединения даже при наличии persistence
 * rows на classpath маппера документов.
 */
@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
@Import(OpenSearchClientConfiguration.class)
@EnableConfigurationProperties(OpenSearchMigratorProperties.class)
public class OpenSearchMigratorApplication {

    /**
     * Создаёт приложение и передаёт его общему lifecycle-контракту.
     *
     * @param args стандартные аргументы Spring Boot и переопределения свойств подключения/схемы
     */
    public static void main(String[] args) {
        run(new SpringApplication(OpenSearchMigratorApplication.class), args);
    }

    /**
     * Выполняет provisioning только после того, как ссылка на контекст уже доступна. Try-with-resources гарантированно
     * закрывает контекст при успехе и исключении, а исходное исключение продолжает путь к процессу без замены другим
     * результатом. Этот вход принимает SpringApplication и позволяет проверить lifecycle с внешними initializers.
     *
     * @param application настроенное Boot-приложение, для которого создаётся новый контекст
     * @param args стандартные аргументы Spring Boot и переопределения свойств подключения/схемы
     */
    static void run(SpringApplication application, String[] args) {
        try (ConfigurableApplicationContext context = application.run(args)) {
            context.getBean(OpenSearchSchemaProvisioner.class).provision();
        }
    }

    /**
     * Создаёт системные часы UTC, если приложение не предоставило собственный bean Clock.
     *
     * @return часы для детерминированного выбора current/next buckets
     */
    @Bean
    @ConditionalOnMissingBean
    Clock openSearchMigratorClock() {
        return Clock.systemUTC();
    }

    /**
     * Собирает provisioner с заданным ownership ресурсов и общими часами. Bean создаётся при старте и использует уже
     * существующий client, не открывая второй transport.
     *
     * @param client общий client приложения
     * @param properties проверенный prefix создаваемой схемы
     * @param clock источник времени для current/next buckets
     * @return provisioner, готовый к однократному вызову после создания контекста
     */
    @Bean
    OpenSearchSchemaProvisioner openSearchSchemaProvisioner(
            OpenSearchClient client,
            OpenSearchMigratorProperties properties,
            Clock clock,
            @Value("${tcs.retention.partition-width:10m}") Duration bucketDuration,
            @Value("${tcs.opensearch.schema.refresh-interval:1s}") Duration searchRefreshInterval) {
        return new OpenSearchSchemaProvisioner(
                client, properties.prefix(), clock, bucketDuration, searchRefreshInterval);
    }
}
