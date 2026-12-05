package ru.aasmc.opentelemetrydemo.idp;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestConstructor;
import ru.aasmc.tracing.starter.KafkaSpanExporter;

@SpringBootTest
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@DisplayName("Контекст idp-service")
class IdpServiceApplicationTests {

    private final List<SpanExporter> spanExporters;

    IdpServiceApplicationTests(List<SpanExporter> spanExporters) {
        this.spanExporters = spanExporters;
    }

    @Test
    @DisplayName("Стартер регистрирует экспорт спанов в Kafka")
    void contextLoads() {
        assertThat(spanExporters).singleElement().isInstanceOf(KafkaSpanExporter.class);
    }
}
