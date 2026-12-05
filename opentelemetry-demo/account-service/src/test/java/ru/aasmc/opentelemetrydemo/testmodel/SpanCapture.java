package ru.aasmc.opentelemetrydemo.testmodel;

import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.List;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** Отдельный процессор не регистрирует exporter как бин, иначе Boot продублирует каждый спан через batch processor. */
@TestConfiguration(proxyBeanMethods = false)
public class SpanCapture {

    private final InMemorySpanExporter spans = InMemorySpanExporter.create();

    @Bean
    SpanProcessor inMemorySpanProcessor() {
        return SimpleSpanProcessor.create(spans);
    }

    public void reset() {
        spans.reset();
    }

    public List<SpanData> finishedSpans() {
        return spans.getFinishedSpanItems();
    }
}
