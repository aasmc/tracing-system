package ru.aasmc.tracing.collector.testmodel.ingest;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.testing.trace.TestSpanData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.collector.testmodel.domain.TestTime;

/**
 * Золотые записи сценария входа через IdP: по одной записи стартера на каждый из трёх трейсов {@link IdpScenario}.
 * Всё детерминировано — идентификаторы, времена и атрибуты фиксированы сценарием, — поэтому байты записей
 * меняются только вместе с кодировкой стартера.
 */
public final class IdpOtlpRecords {

    private static final Resource IDP =
            Resource.create(Attributes.of(AttributeKey.stringKey("service.name"), "idp-auth-service"));
    private static final Resource SHOP =
            Resource.create(Attributes.of(AttributeKey.stringKey("service.name"), "book-store-service"));
    private static final Set<String> REGISTERED_SEARCHABLE_KEYS =
            Set.of(IdpScenario.SESSION_KEY, IdpScenario.CODE_KEY, "user_id", "client_id");
    private static final Duration EXPORT_DELAY = Duration.ofSeconds(1);
    private static final Duration SPAN_DURATION = Duration.ofMillis(5);

    private IdpOtlpRecords() {}

    /**
     * Одна золотая запись: имя (имя файла без расширения), ожидаемый ключ, ожидаемые поисковые заголовки и сама
     * запись. Ожидания вычисляются из сценария, а не из записи, поэтому проверяют её независимо.
     */
    public record Golden(
            String name, String traceIdHex, Set<String> searchableKeys, ConsumerRecord<String, byte[]> record) {

        public Golden {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(traceIdHex, "traceIdHex");
            searchableKeys = Set.copyOf(searchableKeys);
            Objects.requireNonNull(record, "record");
        }
    }

    /** Три золотые записи: T1 — пароль, T2 — второй фактор, T3 — обмен кода на токен. */
    public static List<Golden> all() {
        return List.of(
                golden("idp-t1-first-factor", IdpScenario.T1, IdpScenario.T1_SPAN, IDP, "POST /login/first-factor"),
                golden("idp-t2-second-factor", IdpScenario.T2, IdpScenario.T2_SPAN, IDP, "POST /login/second-factor"),
                golden(
                        "idp-t3-token",
                        IdpScenario.T3,
                        DomainIds.spanId("e457b5a2e4d86bd1"),
                        SHOP,
                        "POST /oauth/token"));
    }

    private static Golden golden(String name, TraceId traceId, SpanId spanId, Resource resource, String spanName) {
        List<Correlation> correlations = IdpScenario.allStored().stream()
                .filter(correlation -> correlation.traceId().equals(traceId))
                .toList();
        AttributesBuilder attributes = Attributes.builder();
        Set<String> searchable = new TreeSet<>();
        for (Correlation correlation : correlations) {
            attributes.put(AttributeKey.stringKey(correlation.key()), correlation.value());
            if (REGISTERED_SEARCHABLE_KEYS.contains(correlation.key())) {
                searchable.add(correlation.key());
            }
        }
        Instant start = correlations.getFirst().spanStart();
        long startNanos = TestTime.at(start).value();
        SpanData span = TestSpanData.builder()
                .setSpanContext(SpanContext.create(
                        traceId.toHex(), spanId.toHex(), TraceFlags.getSampled(), TraceState.getDefault()))
                .setParentSpanContext(SpanContext.getInvalid())
                .setResource(resource)
                .setInstrumentationScopeInfo(InstrumentationScopeInfo.create("ru.aasmc.idp"))
                .setName(spanName)
                .setKind(SpanKind.SERVER)
                .setStartEpochNanos(startNanos)
                .setEndEpochNanos(startNanos + SPAN_DURATION.toNanos())
                .setAttributes(attributes.build())
                .setStatus(StatusData.unset())
                .setHasEnded(true)
                .build();
        ConsumerRecord<String, byte[]> record =
                OtlpRecords.encode(start.plus(EXPORT_DELAY), REGISTERED_SEARCHABLE_KEYS, List.of(span));
        return new Golden(name, traceId.toHex(), searchable, record);
    }
}
