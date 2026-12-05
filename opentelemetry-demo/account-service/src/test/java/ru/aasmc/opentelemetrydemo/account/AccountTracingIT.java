package ru.aasmc.opentelemetrydemo.account;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.util.List;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.test.context.TestConstructor;
import ru.aasmc.opentelemetrydemo.testmodel.RecordingKafkaExporter;
import ru.aasmc.opentelemetrydemo.testmodel.SpanCapture;
import ru.aasmc.opentelemetrydemo.testmodel.TracingProbe;
import ru.aasmc.tracing.starter.KafkaSpanExporter;

@SpringBootTest
@Import(SpanCapture.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@DisplayName("L-04: трассировка account-service")
class AccountTracingIT {

    private final List<SpanExporter> spanExporters;
    private final SpanCapture spanCapture;
    private final Tracer tracer;
    private final Environment environment;

    AccountTracingIT(
            List<SpanExporter> spanExporters, SpanCapture spanCapture, Tracer tracer, Environment environment) {
        this.spanExporters = spanExporters;
        this.spanCapture = spanCapture;
        this.tracer = tracer;
        this.environment = environment;
    }

    @Test
    @DisplayName("Стартер создаёт KafkaSpanExporter, а ресурс и порт отличают account")
    void starterExporterAndServiceIdentityArePresent() {
        assertThat(spanExporters).singleElement().isInstanceOf(KafkaSpanExporter.class);
        assertThat(environment.getProperty("spring.application.name")).isEqualTo("account-service");
        assertThat(environment.getProperty("server.port")).isEqualTo("8083");
        SpanData span = TracingProbe.capture(spanCapture, tracer, "l04-account");
        assertThat(span.getResource().getAttribute(AttributeKey.stringKey("service.name")))
                .isEqualTo("account-service");

        try (RecordingKafkaExporter recording = new RecordingKafkaExporter()) {
            ProducerRecord<String, byte[]> record = recording.export(span);
            assertThat(record.topic()).isEqualTo("otlp-traces-test");
            assertThat(record.key()).isEqualTo(span.getTraceId());
            assertThat(record.value()).isNotEmpty();
        }
    }
}
