package ru.aasmc.opentelemetrydemo.testmodel;

import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.mock.MockProducerFactory;
import ru.aasmc.tracing.starter.KafkaSpanExporter;
import ru.aasmc.tracing.starter.SearchableAttributeKeys;

/** Экспортёр настоящего стартера поверх MockProducer: проверяет Kafka-запись без брокера. */
public final class RecordingKafkaExporter implements AutoCloseable {

    private final MockProducer<String, byte[]> producer =
            new MockProducer<>(true, null, new StringSerializer(), new ByteArraySerializer());
    private final KafkaSpanExporter exporter;

    public RecordingKafkaExporter() {
        KafkaTemplate<String, byte[]> template = new KafkaTemplate<>(new MockProducerFactory<>(() -> producer));
        exporter = new KafkaSpanExporter(template, "otlp-traces-test", new SearchableAttributeKeys(List.of()));
    }

    public ProducerRecord<String, byte[]> export(SpanData span) {
        CompletableResultCode result = exporter.export(List.of(span)).join(1, TimeUnit.SECONDS);
        if (!result.isSuccess()) {
            throw new IllegalStateException("Recording Kafka export failed");
        }
        if (producer.history().size() != 1) {
            throw new IllegalStateException("Expected exactly one recording Kafka record");
        }
        return producer.history().getFirst();
    }

    @Override
    public void close() {
        producer.close();
    }
}
