package ru.aasmc.tracing.collector.domain.trace;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;

/**
 * Один OTLP-спан: хронометрируемая операция трейса. Хранится один раз и никогда не обновляется.
 *
 * <p>Правила: спан, завершившийся раньше своего начала, отклоняется с {@code INVALID_TIME}, спан, являющийся
 * собственным родителем, — с {@code INVALID_SPAN}. События и связи — неизменяемые копии.
 *
 * @param traceId трейс
 * @param spanId спан
 * @param parentSpanId родительский спан или {@code null} у корневого; {@link #parent()} отдаёт то же как
 *     {@code Optional}
 * @param name имя операции
 * @param kind вид спана
 * @param start время начала
 * @param end время окончания, не раньше {@code start}
 * @param status статус
 * @param flags флаги OTLP-спана: W3C trace flags в младшем байте, неизвестные биты сохраняются
 * @param traceState W3C {@code tracestate}; {@code ""}, если его нет
 * @param attributes атрибуты спана
 * @param events события спана
 * @param links связи с другими спанами
 * @param dropped что производитель отбросил из спана
 */
public record Span(
        TraceId traceId,
        SpanId spanId,
        @Nullable SpanId parentSpanId,
        String name,
        SpanKind kind,
        EpochNanos start,
        EpochNanos end,
        SpanStatus status,
        int flags,
        String traceState,
        Attributes attributes,
        List<SpanEvent> events,
        List<SpanLink> links,
        DroppedCounts dropped) {

    public Span {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(spanId, "spanId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(traceState, "traceState");
        Objects.requireNonNull(attributes, "attributes");
        Objects.requireNonNull(dropped, "dropped");
        require(end.value() >= start.value(), ViolationCode.INVALID_TIME, "span " + spanId + " ends before it starts");
        require(!spanId.equals(parentSpanId), ViolationCode.INVALID_SPAN, "span " + spanId + " is its own parent");
        events = List.copyOf(events);
        links = List.copyOf(links);
    }

    /** {@code end − start} в наносекундах. */
    public long durationNanos() {
        return end.value() - start.value();
    }

    /** Родительский спан или пусто у корневого. */
    public Optional<SpanId> parent() {
        return Optional.ofNullable(parentSpanId);
    }

    /** Не имеет ли спан родителя. */
    public boolean isRoot() {
        return parentSpanId == null;
    }

    /** Является ли код статуса {@code ERROR}. */
    public boolean isError() {
        return status.isError();
    }
}
