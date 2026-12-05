package ru.aasmc.tracing.collector.testmodel.ingest;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.testing.trace.TestSpanData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.mock.MockProducerFactory;
import ru.aasmc.tracing.starter.KafkaSpanExporter;
import ru.aasmc.tracing.starter.SearchableAttributeKeys;

/**
 * Строит записи {@code otlp-traces} настоящим экспортёром стартера — тем самым кодом, которым сервисы делятся
 * трейсами в бою, — без брокера: отправка записывается мок-продюсером, поэтому ключ, значение и заголовки
 * получаются в точности проводными.
 */
public final class OtlpRecords {

    public static final String TOPIC = "otlp-traces";

    private static final Duration SPAN_DURATION = Duration.ofMillis(5);

    private OtlpRecords() {}

    /**
     * Кодирует спаны одного трейса так, как их отправил бы сервис со стартером.
     *
     * @param timestamp метка записи — время, которое брокер поставил бы при приёме
     * @param registeredSearchableKeys ключи, зарегистрированные у продюсера как поисковые; в заголовки попадают
     *     только те из них, что встречаются в спанах
     * @param spans спаны ровно одного трейса
     * @return запись с ключом — идентификатором трейса, значением OTLP/protobuf и заголовками поисковых ключей
     */
    public static ConsumerRecord<String, byte[]> encode(
            Instant timestamp, Collection<String> registeredSearchableKeys, List<SpanData> spans) {
        MockProducer<String, byte[]> producer =
                new MockProducer<>(true, null, new StringSerializer(), new ByteArraySerializer());
        KafkaSpanExporter exporter = new KafkaSpanExporter(
                new KafkaTemplate<>(new MockProducerFactory<>(() -> producer)),
                TOPIC,
                new SearchableAttributeKeys(registeredSearchableKeys));
        if (!exporter.export(spans).isSuccess() || producer.history().size() != 1) {
            throw new IllegalArgumentException("spans must form exactly one exported trace record");
        }
        ProducerRecord<String, byte[]> sent = producer.history().getFirst();
        return wrap(sent.key(), sent.value(), sent.headers(), timestamp);
    }

    /**
     * Односпановая запись произвольного трейса через настоящий экспортёр — для тестов, которым нужны уникальные
     * идентификаторы. Сервис — {@code test-service}, спан длится 5 мс.
     */
    public static ConsumerRecord<String, byte[]> singleSpan(
            String traceIdHex,
            String spanIdHex,
            Instant start,
            Instant timestamp,
            Map<String, String> attributes,
            Collection<String> registeredSearchableKeys) {
        return singleSpan(
                traceIdHex, spanIdHex, start, timestamp, attributes, registeredSearchableKeys, StatusData.unset());
    }

    /** Односпановая запись с ошибочным статусом — для сценариев липкого признака ошибки важного трейса. */
    public static ConsumerRecord<String, byte[]> errorSpan(
            String traceIdHex,
            String spanIdHex,
            Instant start,
            Instant timestamp,
            Map<String, String> attributes,
            Collection<String> registeredSearchableKeys) {
        return singleSpan(
                traceIdHex,
                spanIdHex,
                start,
                timestamp,
                attributes,
                registeredSearchableKeys,
                StatusData.error(),
                "test-service");
    }

    /** Односпановая запись с явным именем сервиса — для сценариев, которым нужны разные ресурсы. */
    public static ConsumerRecord<String, byte[]> singleSpan(
            String traceIdHex,
            String spanIdHex,
            Instant start,
            Instant timestamp,
            Map<String, String> attributes,
            Collection<String> registeredSearchableKeys,
            String serviceName) {
        return singleSpan(
                traceIdHex,
                spanIdHex,
                start,
                timestamp,
                attributes,
                registeredSearchableKeys,
                StatusData.unset(),
                serviceName);
    }

    private static ConsumerRecord<String, byte[]> singleSpan(
            String traceIdHex,
            String spanIdHex,
            Instant start,
            Instant timestamp,
            Map<String, String> attributes,
            Collection<String> registeredSearchableKeys,
            StatusData status) {
        return singleSpan(
                traceIdHex, spanIdHex, start, timestamp, attributes, registeredSearchableKeys, status, "test-service");
    }

    private static ConsumerRecord<String, byte[]> singleSpan(
            String traceIdHex,
            String spanIdHex,
            Instant start,
            Instant timestamp,
            Map<String, String> attributes,
            Collection<String> registeredSearchableKeys,
            StatusData status,
            String serviceName) {
        AttributesBuilder attributesBuilder = Attributes.builder();
        attributes.forEach((key, value) -> attributesBuilder.put(AttributeKey.stringKey(key), value));
        long startNanos = start.getEpochSecond() * 1_000_000_000L + start.getNano();
        SpanData span = TestSpanData.builder()
                .setSpanContext(
                        SpanContext.create(traceIdHex, spanIdHex, TraceFlags.getSampled(), TraceState.getDefault()))
                .setParentSpanContext(SpanContext.getInvalid())
                .setResource(Resource.create(Attributes.of(AttributeKey.stringKey("service.name"), serviceName)))
                .setInstrumentationScopeInfo(InstrumentationScopeInfo.create("ru.aasmc.test"))
                .setName("op-" + spanIdHex)
                .setKind(SpanKind.SERVER)
                .setStartEpochNanos(startNanos)
                .setEndEpochNanos(startNanos + SPAN_DURATION.toNanos())
                .setAttributes(attributesBuilder.build())
                .setStatus(status)
                .setHasEnded(true)
                .build();
        return encode(timestamp, registeredSearchableKeys, List.of(span));
    }

    /** Копия записи с другой меткой времени — например, {@code -1} (метки нет) или старой. */
    public static ConsumerRecord<String, byte[]> withTimestamp(
            ConsumerRecord<String, byte[]> record, long epochMillis) {
        return new ConsumerRecord<>(
                record.topic(),
                record.partition(),
                record.offset(),
                epochMillis,
                TimestampType.CREATE_TIME,
                -1,
                -1,
                record.key(),
                record.value(),
                record.headers(),
                Optional.empty());
    }

    /** Запись с пустым {@code ExportTraceServiceRequest}: валидна и не несёт спанов. */
    public static ConsumerRecord<String, byte[]> emptyRequest(Instant timestamp) {
        return wrap(
                "00000000000000000000000000000000",
                ExportTraceServiceRequest.getDefaultInstance().toByteArray(),
                new RecordHeaders(),
                timestamp);
    }

    private static ConsumerRecord<String, byte[]> wrap(String key, byte[] value, Headers headers, Instant timestamp) {
        return new ConsumerRecord<>(
                TOPIC,
                0,
                0L,
                timestamp.toEpochMilli(),
                TimestampType.CREATE_TIME,
                -1,
                -1,
                key,
                value,
                headers,
                Optional.empty());
    }
}
