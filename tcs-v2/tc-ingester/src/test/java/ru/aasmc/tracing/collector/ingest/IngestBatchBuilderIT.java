package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;
import ru.aasmc.tracing.collector.domain.attribute.SearchableKeys;
import ru.aasmc.tracing.collector.domain.trace.InstrumentationScope;
import ru.aasmc.tracing.collector.domain.trace.Resource;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.ingest.decode.DecodedRecord;
import ru.aasmc.tracing.collector.ingest.decode.DecodedResourceSpans;
import ru.aasmc.tracing.collector.ingest.decode.DecodedScopeSpans;
import ru.aasmc.tracing.collector.ingest.write.IngestBatchBuilder;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.domain.TestTime;

/**
 * Построение пакета записи из разобранных записей. Входы собираются в памяти доменными построителями, поэтому
 * тест не зависит от декодера. Ограничения индексирования проверяются на локальных экземплярах построителя с
 * маленькими пределами.
 */
@IngesterIT
class IngestBatchBuilderIT {

    private static final Instant T1 = Instant.parse("2026-11-28T09:20:00Z");
    private static final Instant T2 = Instant.parse("2026-11-28T09:30:00Z");
    private static final Instant START = Instant.parse("2026-11-28T09:15:00Z");
    private static final byte[] RESOURCE_BYTES = "resource-of-svc-a".getBytes(StandardCharsets.UTF_8);

    private final IngestBatchBuilder builder;

    IngestBatchBuilderIT(IngestBatchBuilder builder) {
        this.builder = builder;
    }

    @Test
    @DisplayName("индексируются только ключи из заголовков и настроек; прочие атрибуты хранятся без индекса")
    void given_mixedAttributes_when_build_then_onlySearchableIndexed() {
        Span span = aSpan().traceId(DomainIds.traceId("cc420000000000000000000000000001"))
                .spanId("cc42000000000001")
                .start(START)
                .attributes(attributes()
                        .put("h.key", "from-header")
                        .put("cfg.key", "from-config")
                        .put("plain", "stored-only")
                        .build())
                .build();
        DecodedRecord.Accepted accepted = accepted(RESOURCE_BYTES, null, resourceAttributes("svc-a"), span);

        IngestBatch batch = builder.build(
                        List.of(stamped(accepted, T1, SearchableKeys.of(List.of("h.key"), List.of("cfg.key")))))
                .batch();

        assertThat(batch.attributes())
                .extracting(row -> row.key() + "=" + row.value())
                .containsExactlyInAnyOrder("h.key=from-header", "cfg.key=from-config");
        assertThat(batch.spans()).hasSize(1);
        assertThat(batch.spans().getFirst().attributesJson()).contains("plain");
    }

    @Test
    @DisplayName("значения длиннее предела не индексируются, а число строк на спан ограничено")
    void given_longValuesAndManyValues_when_buildWithSmallLimits_then_capped() {
        IngestBatchBuilder small = new IngestBatchBuilder(3, 2);
        Span span = aSpan().traceId(DomainIds.traceId("cc420000000000000000000000000002"))
                .spanId("cc42000000000002")
                .start(START)
                .attributes(attributes()
                        .put(
                                "k",
                                new AttributeValue.ArrayValue(List.of(
                                        new AttributeValue.StringValue("ab"),
                                        new AttributeValue.StringValue("abcd"),
                                        new AttributeValue.StringValue("c"))))
                        .put("k2", "zz")
                        .build())
                .build();
        DecodedRecord.Accepted accepted = accepted(RESOURCE_BYTES, null, resourceAttributes("svc-a"), span);

        IngestBatchBuilder.BuiltBatch built =
                small.build(List.of(stamped(accepted, T1, SearchableKeys.of(List.of("k", "k2"), List.of()))));
        IngestBatch batch = built.batch();

        assertThat(batch.attributes()).hasSize(2);
        assertThat(batch.attributes())
                .allSatisfy(row -> assertThat(row.value().length()).isLessThanOrEqualTo(3));
        assertThat(batch.attributes())
                .allSatisfy(row -> assertThat(List.of("ab", "c", "zz")).contains(row.value()));
        // "abcd" длиннее предела 3: форма не проиндексирована и посчитана как слишком длинная
        assertThat(built.tooLongValues()).isEqualTo(1);
    }

    @Test
    @DisplayName("строка ресурса несёт хеш исходных байтов ресурса, а спаны копируют service.name")
    void given_resource_when_build_then_hashAndServiceName() {
        String schemaUrl = "https://opentelemetry.io/schemas/1.24.0";
        Span span = aSpan().traceId(DomainIds.traceId("cc420000000000000000000000000003"))
                .spanId("cc42000000000003")
                .start(START)
                .build();
        DecodedRecord.Accepted withName = accepted(RESOURCE_BYTES, schemaUrl, resourceAttributes("svc-a"), span);
        DecodedRecord.Accepted withoutName = accepted(
                "resource-without-name".getBytes(StandardCharsets.UTF_8),
                null,
                Attributes.empty(),
                aSpan().traceId(DomainIds.traceId("cc420000000000000000000000000004"))
                        .spanId("cc42000000000004")
                        .start(START)
                        .build());

        IngestBatch batch = builder.build(List.of(
                        stamped(withName, T1, SearchableKeys.of(List.of(), List.of())),
                        stamped(withoutName, T1, SearchableKeys.of(List.of(), List.of()))))
                .batch();

        assertThat(batch.resources()).hasSize(2);
        assertThat(batch.resources()).anySatisfy(row -> {
            assertThat(row.hash())
                    .isEqualTo(ResourceHash.of(RESOURCE_BYTES, schemaUrl).value());
            assertThat(row.schemaUrl()).isEqualTo(schemaUrl);
            assertThat(row.seenAt()).isEqualTo(T1);
            assertThat(row.attributesJson()).contains("svc-a");
        });
        assertThat(batch.spans())
                .anySatisfy(row -> assertThat(row.serviceName()).isEqualTo("svc-a"))
                .anySatisfy(row -> assertThat(row.serviceName()).isEqualTo("unknown_service"));
    }

    @Test
    @DisplayName("повторные записи дедуплицируются, и ресурс хранит наибольшее время появления")
    void given_repeatedRecords_when_build_then_deduplicated() {
        Span spanA = aSpan().traceId(DomainIds.traceId("cc420000000000000000000000000005"))
                .spanId("cc42000000000005")
                .start(START)
                .build();
        Span spanC = aSpan().traceId(DomainIds.traceId("cc420000000000000000000000000006"))
                .spanId("cc42000000000006")
                .start(START)
                .build();
        SearchableKeys noKeys = SearchableKeys.of(List.of(), List.of());

        IngestBatch batch = builder.build(List.of(
                        stamped(accepted(RESOURCE_BYTES, null, resourceAttributes("svc-a"), spanA), T1, noKeys),
                        stamped(accepted(RESOURCE_BYTES, null, resourceAttributes("svc-a"), spanA), T1, noKeys),
                        stamped(accepted(RESOURCE_BYTES, null, resourceAttributes("svc-a"), spanC), T2, noKeys)))
                .batch();

        assertThat(batch.spans()).hasSize(2);
        assertThat(batch.resources()).hasSize(1);
        assertThat(batch.resources().getFirst().seenAt()).isEqualTo(T2);
    }

    @Test
    @DisplayName("начало спана усекается до микросекунд, а длительность остаётся точной в наносекундах")
    void given_nanosecondTimes_when_build_then_startTruncatedDurationExact() {
        Instant startWithNanos = Instant.parse("2026-11-28T09:15:00.123456789Z");
        Span span = aSpan().traceId(DomainIds.traceId("cc420000000000000000000000000007"))
                .spanId("cc42000000000007")
                .start(startWithNanos)
                .duration(Duration.ofNanos(1500))
                .build();

        IngestBatch batch = builder.build(List.of(stamped(
                        accepted(RESOURCE_BYTES, null, resourceAttributes("svc-a"), span),
                        T1,
                        SearchableKeys.of(List.of(), List.of()))))
                .batch();

        assertThat(batch.spans().getFirst().startTime()).isEqualTo(Instant.parse("2026-11-28T09:15:00.123456Z"));
        assertThat(batch.spans().getFirst().durationNanos()).isEqualTo(1500L);
    }

    @Test
    @DisplayName(
            "события, ссылки, счётчики потерянного, статус, tracestate и область видимости кодируются в строку спана")
    void given_fullSpan_when_build_then_allColumnsFilled() {
        Span child = aSpan().traceId(DomainIds.traceId("cc420000000000000000000000000008"))
                .spanId("cc42000000000008")
                .parent(DomainIds.spanId("cc42000000000009"))
                .start(START)
                .status(new ru.aasmc.tracing.collector.domain.trace.SpanStatus(
                        ru.aasmc.tracing.collector.domain.trace.StatusCode.ERROR, "boom"))
                .traceState("vendor=1")
                .events(List.of(new ru.aasmc.tracing.collector.domain.trace.SpanEvent(
                        "ev", TestTime.at(START), attributes().put("k", "v").build(), 2)))
                .links(List.of(new ru.aasmc.tracing.collector.domain.trace.SpanLink(
                        DomainIds.traceId("cc420000000000000000000000000009"),
                        DomainIds.spanId("cc42000000000009"),
                        "link=1",
                        Attributes.empty(),
                        0)))
                .dropped(new ru.aasmc.tracing.collector.domain.trace.DroppedCounts(1, 2, 3))
                .build();
        DecodedRecord.Accepted accepted = new DecodedRecord.Accepted(List.of(new DecodedResourceSpans(
                new Resource(resourceAttributes("svc-a"), ""),
                RESOURCE_BYTES,
                List.of(new DecodedScopeSpans(
                        new InstrumentationScope(
                                "scope", "1.2", attributes().put("sk", "sv").build()),
                        List.of(child))))));

        IngestBatch batch = builder.build(List.of(stamped(accepted, T1, SearchableKeys.of(List.of(), List.of()))))
                .batch();

        ru.aasmc.tracing.collector.persistence.SpanRow row = batch.spans().getFirst();
        assertThat(row.parentSpanId())
                .isEqualTo(DomainIds.spanId("cc42000000000009").value());
        assertThat(row.statusMessage()).isEqualTo("boom");
        assertThat(row.traceState()).isEqualTo("vendor=1");
        assertThat(row.scopeVersion()).isEqualTo("1.2");
        assertThat(row.scopeAttributesJson()).contains("sk");
        assertThat(row.droppedCountsJson()).contains("\"events\":2");
        assertThat(row.eventsJson()).contains("\"ev\"");
        assertThat(row.linksJson()).contains("link=1");
    }

    private static IngestBatchBuilder.StampedRecord stamped(
            DecodedRecord.Accepted accepted, Instant receivedAt, SearchableKeys keys) {
        return new IngestBatchBuilder.StampedRecord(accepted, receivedAt, keys);
    }

    private static DecodedRecord.Accepted accepted(
            byte[] resourceBytes, String schemaUrl, Attributes resourceAttributes, Span... spans) {
        return new DecodedRecord.Accepted(List.of(new DecodedResourceSpans(
                new Resource(resourceAttributes, schemaUrl == null ? "" : schemaUrl),
                resourceBytes,
                List.of(new DecodedScopeSpans(
                        new InstrumentationScope("test-scope", "", Attributes.empty()), List.of(spans))))));
    }

    private static Attributes resourceAttributes(String serviceName) {
        return attributes().put("service.name", serviceName).build();
    }
}
