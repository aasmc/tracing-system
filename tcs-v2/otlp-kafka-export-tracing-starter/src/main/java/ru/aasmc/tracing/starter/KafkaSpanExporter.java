package ru.aasmc.tracing.starter;

import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Экспортирует каждый пакет как одну Kafka-запись на трейс. Ключ — идентификатор трейса в шестнадцатеричном виде
 * нижнего регистра, значение — {@code ExportTraceServiceRequest} в OTLP/protobuf, а каждый заголовок
 * {@value #SEARCHABLE_ATTRIBUTE_HEADER} называет искомый ключ атрибута, встречающийся в спанах записи. Поэтому один
 * трейс может прийти в нескольких записях.
 *
 * <p>Экспортёр владеет продюсером шаблона: {@link #shutdown()} сбрасывает и закрывает его.
 */
public class KafkaSpanExporter implements SpanExporter {

    public static final String SEARCHABLE_ATTRIBUTE_HEADER = "tcs-searchable-attribute";

    private static final Logger log = LoggerFactory.getLogger(KafkaSpanExporter.class);

    private final KafkaTemplate<String, byte[]> kafkaTemplate;
    private final String topic;
    private final SearchableAttributeKeys searchableKeys;
    private final AtomicBoolean shutdown = new AtomicBoolean();

    /**
     * Кодирует пустой запрос один раз, чтобы версия OpenTelemetry SDK с внутренним кодировщиком, отличающимся от
     * того, с которым собран этот стартер, падала при старте, а не при каждом экспорте.
     */
    public KafkaSpanExporter(
            KafkaTemplate<String, byte[]> kafkaTemplate, String topic, SearchableAttributeKeys searchableKeys) {
        OtlpTraceRequestEncoder.encode(List.of());
        this.kafkaTemplate = kafkaTemplate;
        this.topic = topic;
        this.searchableKeys = searchableKeys;
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        if (shutdown.get()) {
            return CompletableResultCode.ofFailure();
        }
        Map<String, List<SpanData>> spansByTrace = new LinkedHashMap<>();
        for (SpanData span : spans) {
            spansByTrace
                    .computeIfAbsent(span.getTraceId(), ignored -> new ArrayList<>())
                    .add(span);
        }
        BatchFailures failures = new BatchFailures();
        List<CompletableResultCode> results = new ArrayList<>(spansByTrace.size());
        spansByTrace.forEach((traceId, traceSpans) -> results.add(exportTrace(traceId, traceSpans, failures)));
        CompletableResultCode batch = CompletableResultCode.ofAll(results);
        batch.whenComplete(() -> failures.logIfAny(spansByTrace.size()));
        return batch;
    }

    private CompletableResultCode exportTrace(String traceId, List<SpanData> spans, BatchFailures failures) {
        try {
            ProducerRecord<String, byte[]> record = new ProducerRecord<>(
                    topic, null, traceId, OtlpTraceRequestEncoder.encode(spans), searchableKeyHeaders(spans));
            CompletableResultCode result = new CompletableResultCode();
            kafkaTemplate.send(record).whenComplete((metadata, exception) -> {
                if (exception == null) {
                    result.succeed();
                } else {
                    failures.add(traceId, exception);
                    result.failExceptionally(exception);
                }
            });
            return result;
        } catch (RuntimeException | LinkageError exception) {
            failures.add(traceId, exception);
            return CompletableResultCode.ofExceptionalFailure(exception);
        }
    }

    private List<Header> searchableKeyHeaders(List<SpanData> spans) {
        Set<String> present = new LinkedHashSet<>();
        for (SpanData span : spans) {
            span.getAttributes().forEach((key, value) -> {
                if (searchableKeys.contains(key.getKey())) {
                    present.add(key.getKey());
                }
            });
        }
        return present.stream()
                .<Header>map(key -> new RecordHeader(SEARCHABLE_ATTRIBUTE_HEADER, key.getBytes(StandardCharsets.UTF_8)))
                .toList();
    }

    @Override
    public CompletableResultCode flush() {
        try {
            kafkaTemplate.flush();
            return CompletableResultCode.ofSuccess();
        } catch (RuntimeException exception) {
            log.warn("Failed to flush the Kafka trace producer", exception);
            return CompletableResultCode.ofExceptionalFailure(exception);
        }
    }

    /** Сбрасывает и закрывает продюсер один раз; последующие экспорты завершаются неудачей. */
    @Override
    public CompletableResultCode shutdown() {
        if (!shutdown.compareAndSet(false, true)) {
            return CompletableResultCode.ofSuccess();
        }
        CompletableResultCode flushed = flush();
        kafkaTemplate.getProducerFactory().reset();
        return flushed;
    }

    /** Собирает неудачные трейсы одного пакета, чтобы сбой логировал одну строку на пакет, а не на трейс. */
    private final class BatchFailures {

        private final AtomicInteger count = new AtomicInteger();
        private final AtomicReference<Throwable> first = new AtomicReference<>();

        void add(String traceId, Throwable exception) {
            count.incrementAndGet();
            first.compareAndSet(null, exception);
            log.debug("Failed to export trace {} to Kafka topic {}", traceId, topic, exception);
        }

        void logIfAny(int traces) {
            if (count.get() > 0) {
                // последний аргумент — само исключение, поэтому в лог попадает и стек
                log.warn(
                        "Failed to export {} of {} traces to Kafka topic {}",
                        count.get(),
                        traces,
                        topic,
                        NestedExceptionUtils.getMostSpecificCause(first.get()));
            }
        }
    }
}
