package ru.aasmc.tracing.testinfra;

import java.util.Map;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

/**
 * Передаёт direct OpenSearch properties до оценки условных bean definitions. Это необходимо, потому что отложенная
 * регистрация client/transport проверяет наличие URI раньше создания обычных beans. Initializer существует только в
 * test-infra classpath и использует тот же JVM-singleton контейнер, не создавая второй client или DataSource.
 */
public final class OpenSearchTestContextInitializer
        implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    /**
     * Добавляет URI, тестовые credentials, insecure HTTP и ограничения пула с высшим приоритетом. Значения доступны
     * и binder, и condition evaluation до создания bean definitions.
     *
     * @param applicationContext контекст запускаемого тестового приложения
     */
    @Override
    public void initialize(ConfigurableApplicationContext applicationContext) {
        applicationContext
                .getEnvironment()
                .getPropertySources()
                .addFirst(new MapPropertySource(
                        "testOpenSearch",
                        Map.of(
                                "tcs.opensearch.uris", TcContainers.openSearch().getHttpHostAddress(),
                                "tcs.opensearch.username", "admin",
                                "tcs.opensearch.password", "admin",
                                "tcs.opensearch.insecure", "true",
                                "tcs.opensearch.hostname-verification", "false",
                                "tcs.opensearch.max-connections", "12",
                                "tcs.opensearch.max-connections-per-route", "4",
                                "tcs.opensearch.connection-time-to-live", "10s")));
    }
}
