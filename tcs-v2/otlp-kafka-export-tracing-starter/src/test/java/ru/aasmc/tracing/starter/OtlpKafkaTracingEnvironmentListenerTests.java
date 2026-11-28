package ru.aasmc.tracing.starter;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.bootstrap.DefaultBootstrapContext;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class OtlpKafkaTracingEnvironmentListenerTests {

    private final OtlpKafkaTracingEnvironmentListener listener = new OtlpKafkaTracingEnvironmentListener();

    @Test
    @DisplayName("while the starter exports, Boot's OTLP export is off and every trace is sampled by default")
    void given_exportEnabled_when_environmentPrepared_then_bootExportOffAndFullSampling() {
        StandardEnvironment environment = environment(Map.of());

        listener.onApplicationEvent(prepared(environment));

        assertThat(environment.getProperty("management.tracing.export.otlp.enabled"))
                .isEqualTo("false");
        assertThat(environment.getProperty("management.tracing.sampling.probability"))
                .isEqualTo("1.0");
    }

    @Test
    @DisplayName("explicit application properties win over the starter's defaults")
    void given_explicitBootProperties_when_environmentPrepared_then_explicitValuesKept() {
        StandardEnvironment environment = environment(Map.of(
                "management.tracing.export.otlp.enabled", "true", "management.tracing.sampling.probability", "0.5"));

        listener.onApplicationEvent(prepared(environment));

        assertThat(environment.getProperty("management.tracing.export.otlp.enabled"))
                .isEqualTo("true");
        assertThat(environment.getProperty("management.tracing.sampling.probability"))
                .isEqualTo("0.5");
    }

    @Test
    @DisplayName("with the starter's export disabled, Boot's configuration is left alone")
    void given_exportDisabled_when_environmentPrepared_then_nothingAdded() {
        StandardEnvironment environment = environment(Map.of("tcs.tracing.enabled", "false"));

        listener.onApplicationEvent(prepared(environment));

        assertThat(environment.getProperty("management.tracing.export.otlp.enabled"))
                .isNull();
        assertThat(environment.getProperty("management.tracing.sampling.probability"))
                .isNull();
    }

    @Test
    @DisplayName("the defaults are added once even if the event is published again")
    void given_eventTwice_when_environmentPrepared_then_onePropertySource() {
        StandardEnvironment environment = environment(Map.of());

        listener.onApplicationEvent(prepared(environment));
        listener.onApplicationEvent(prepared(environment));

        assertThat(environment.getPropertySources().stream()
                        .filter(source ->
                                source.getName().equals(OtlpKafkaTracingEnvironmentListener.PROPERTY_SOURCE_NAME)))
                .hasSize(1);
    }

    private static StandardEnvironment environment(Map<String, Object> properties) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", properties));
        return environment;
    }

    private static ApplicationEnvironmentPreparedEvent prepared(StandardEnvironment environment) {
        return new ApplicationEnvironmentPreparedEvent(
                new DefaultBootstrapContext(), new SpringApplication(), new String[0], environment);
    }
}
