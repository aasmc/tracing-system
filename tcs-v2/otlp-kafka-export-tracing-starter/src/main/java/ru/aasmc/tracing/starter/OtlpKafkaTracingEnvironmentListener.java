package ru.aasmc.tracing.starter;

import java.util.Map;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Пока стартер экспортирует ({@code tcs.tracing.enabled}, по умолчанию {@code true}), отключает собственный
 * OTLP-экспорт трейсов Spring Boot и по умолчанию сэмплирует каждый трейс (по умолчанию Boot — 10 %). Настройки
 * добавляются с наименьшим приоритетом, поэтому явные свойства приложения побеждают.
 */
public class OtlpKafkaTracingEnvironmentListener implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

    static final String PROPERTY_SOURCE_NAME = "otlpKafkaTracingDefaults";

    private static final Map<String, Object> DEFAULTS =
            Map.of("management.tracing.export.otlp.enabled", "false", "management.tracing.sampling.probability", "1.0");

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        ConfigurableEnvironment environment = event.getEnvironment();
        boolean exportEnabled = environment.getProperty("tcs.tracing.enabled", Boolean.class, true);
        if (exportEnabled && !environment.getPropertySources().contains(PROPERTY_SOURCE_NAME)) {
            environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE_NAME, DEFAULTS));
        }
    }
}
