package ru.aasmc.tracing.starter;

import java.util.Map;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * While the starter exports ({@code tcs.tracing.enabled}, default {@code true}), turns Spring Boot's own OTLP trace
 * export off and samples every trace by default (Boot's default is 10 %). The settings are added with the lowest
 * precedence, so explicit application properties win.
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
