package ru.aasmc.tracing.starter;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.starter.SpanDataFixtures.CHILD_SPAN;
import static ru.aasmc.tracing.starter.SpanDataFixtures.OTHER_RESOURCE_SPAN;
import static ru.aasmc.tracing.starter.SpanDataFixtures.ROOT_SPAN;
import static ru.aasmc.tracing.starter.SpanDataFixtures.TRACE_FIRST_FACTOR;
import static ru.aasmc.tracing.starter.SpanDataFixtures.TRACE_SECOND_FACTOR;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class KafkaSpanExporterTests {

    private static final String TOPIC = "otlp-traces";

    private final RecordingKafkaTemplate kafka = RecordingKafkaTemplate.create();
    private final SearchableAttributeKeys searchableKeys =
            new SearchableAttributeKeys(List.of("user_id", "idp.auth_session_id"));
    private final KafkaSpanExporter exporter = new KafkaSpanExporter(kafka, TOPIC, searchableKeys);

    @Test
    @DisplayName(
            "пакет с двумя трейсами становится двумя записями с ключом — идентификатором трейса, каждая со своими спанами")
    void given_batchWithTwoTraces_when_exported_then_oneRecordPerTraceKeyedByTraceId() throws Exception {
        List<SpanData> batch = List.of(
                SpanDataFixtures.span(TRACE_FIRST_FACTOR, ROOT_SPAN, Attributes.empty()),
                SpanDataFixtures.span(TRACE_SECOND_FACTOR, OTHER_RESOURCE_SPAN, Attributes.empty()),
                SpanDataFixtures.span(TRACE_FIRST_FACTOR, CHILD_SPAN, Attributes.empty()));

        CompletableResultCode result = exporter.export(batch);

        assertThat(result.isDone()).isFalse();
        assertThat(kafka.sent()).extracting(ProducerRecord::topic).containsOnly(TOPIC);
        assertThat(kafka.sent())
                .extracting(ProducerRecord::key)
                .containsExactly(TRACE_FIRST_FACTOR, TRACE_SECOND_FACTOR);
        assertThat(spanIds(kafka.sent().get(0))).containsExactlyInAnyOrder(ROOT_SPAN, CHILD_SPAN);
        assertThat(spanIds(kafka.sent().get(1))).containsExactly(OTHER_RESOURCE_SPAN);

        kafka.acknowledgeAll();

        assertThat(result.join(1, TimeUnit.SECONDS).isSuccess()).isTrue();
    }

    @Test
    @DisplayName("запись называет каждый поисковый ключ из своих спанов один раз; прочие ключи заголовков не дают")
    void given_spansWithSearchableAndOtherKeys_when_exported_then_oneHeaderPerSearchableKeyPresent() {
        exporter.export(List.of(
                SpanDataFixtures.span(
                        TRACE_FIRST_FACTOR,
                        ROOT_SPAN,
                        Attributes.builder()
                                .put("user_id", "u-42")
                                .put("ratio", 3.0)
                                .build()),
                SpanDataFixtures.span(
                        TRACE_FIRST_FACTOR,
                        CHILD_SPAN,
                        Attributes.builder()
                                .put("user_id", "u-42")
                                .put("idp.auth_session_id", "as-777")
                                .build()),
                SpanDataFixtures.span(
                        TRACE_SECOND_FACTOR,
                        OTHER_RESOURCE_SPAN,
                        Attributes.builder().put("ratio", 1.0).build())));

        assertThat(searchableHeaders(kafka.sent().get(0))).containsExactlyInAnyOrder("user_id", "idp.auth_session_id");
        assertThat(searchableHeaders(kafka.sent().get(1))).isEmpty();
        assertThat(kafka.sent().get(1).headers().toArray()).isEmpty();
    }

    @Test
    @DisplayName("ключ, зарегистрированный после старта, попадает в заголовки позже экспортированных записей")
    void given_keyAddedLater_when_exported_then_headerPresent() {
        searchableKeys.add("client_id");

        exporter.export(List.of(SpanDataFixtures.span(
                TRACE_FIRST_FACTOR,
                ROOT_SPAN,
                Attributes.builder().put("client_id", "bookstore-web").build())));

        assertThat(searchableHeaders(kafka.sent().getFirst())).containsExactly("client_id");
    }

    @Test
    @DisplayName("неудачная отправка делает результат экспорта неуспешным")
    void given_sendFails_when_exported_then_resultFails() {
        CompletableResultCode result =
                exporter.export(List.of(SpanDataFixtures.span(TRACE_FIRST_FACTOR, ROOT_SPAN, Attributes.empty())));

        kafka.failNext(new IllegalStateException("Kafka unavailable"));

        assertThat(result.join(1, TimeUnit.SECONDS).isSuccess()).isFalse();
    }

    @Test
    @DisplayName("когда падает один из двух трейсов, пакет падает, и одно предупреждение называет число")
    void given_oneOfTwoSendsFails_when_exported_then_batchFailsWithOneWarning(CapturedOutput output) {
        CompletableResultCode result = exporter.export(List.of(
                SpanDataFixtures.span(TRACE_FIRST_FACTOR, ROOT_SPAN, Attributes.empty()),
                SpanDataFixtures.span(TRACE_SECOND_FACTOR, OTHER_RESOURCE_SPAN, Attributes.empty())));

        kafka.failNext(new IllegalStateException("Kafka unavailable"));
        kafka.acknowledgeAll();

        assertThat(result.join(1, TimeUnit.SECONDS).isSuccess()).isFalse();
        assertThat(output.getAll().lines().filter(line -> line.contains("WARN") && line.contains(TOPIC)))
                .singleElement()
                .asString()
                .contains("1 of 2 traces");
        // наиболее конкретная причина передаётся последним аргументом, поэтому виден и её стек
        assertThat(output.getAll()).contains("IllegalStateException").contains("Kafka unavailable");
        assertThat(output.getAll()).containsPattern("(?m)^\\s+at ");
    }

    @Test
    @DisplayName("пустой пакет завершается успешно, ничего не отправляя")
    void given_emptyBatch_when_exported_then_successAndNoRecord() {
        CompletableResultCode result = exporter.export(List.of());

        assertThat(result.isSuccess()).isTrue();
        assertThat(kafka.sent()).isEmpty();
    }

    @Test
    @DisplayName("shutdown сбрасывает и закрывает продюсер один раз и отклоняет поздние экспорты")
    void given_shutdown_when_exportingOrShuttingDownAgain_then_rejectedAndProducerClosedOnce() {
        assertThat(exporter.shutdown().isSuccess()).isTrue();
        assertThat(exporter.shutdown().isSuccess()).isTrue();

        CompletableResultCode afterShutdown =
                exporter.export(List.of(SpanDataFixtures.span(TRACE_FIRST_FACTOR, ROOT_SPAN, Attributes.empty())));

        assertThat(kafka.flushes()).isEqualTo(1);
        assertThat(kafka.producerResets()).isEqualTo(1);
        assertThat(afterShutdown.isSuccess()).isFalse();
        assertThat(kafka.sent()).isEmpty();
    }

    @Test
    @DisplayName("flush сбрасывает продюсер")
    void given_exporter_when_flushed_then_producerFlushed() {
        assertThat(exporter.flush().isSuccess()).isTrue();

        assertThat(kafka.flushes()).isEqualTo(1);
    }

    private static List<String> spanIds(ProducerRecord<String, byte[]> record) throws Exception {
        HexFormat hex = HexFormat.of();
        return ExportTraceServiceRequest.parseFrom(record.value()).getResourceSpansList().stream()
                .flatMap(resource -> resource.getScopeSpansList().stream())
                .flatMap(scope -> scope.getSpansList().stream())
                .map(span -> hex.formatHex(span.getSpanId().toByteArray()))
                .toList();
    }

    private static List<String> searchableHeaders(ProducerRecord<String, byte[]> record) {
        return StreamSupport.stream(
                        record.headers()
                                .headers(KafkaSpanExporter.SEARCHABLE_ATTRIBUTE_HEADER)
                                .spliterator(),
                        false)
                .map(header -> new String(header.value(), StandardCharsets.UTF_8))
                .toList();
    }
}
