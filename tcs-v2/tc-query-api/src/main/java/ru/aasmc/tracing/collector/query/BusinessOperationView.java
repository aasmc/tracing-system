package ru.aasmc.tracing.collector.query;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Одна бизнес-операция — например, один вход пользователя, охватывающий несколько трейсов, — со всеми её
 * трейсами и значениями, связывающими их.
 *
 * @param definition имя определения вида операции
 * @param primaryValues различные значения первичного ключа определения (первого в списке ключей); они
 *     идентифицируют операцию для людей, например идентификатор сессии входа
 * @param start самое раннее начало среди трейсов операции; {@code null}, когда операции не принадлежит ни один
 *     сохранённый трейс
 * @param end самое позднее окончание среди трейсов операции; {@code null}, когда операции не принадлежит ни один
 *     сохранённый трейс
 * @param hasErrors есть ли среди трейсов операции хотя бы один спан со статусом {@code ERROR}
 * @param truncated обход остановился по лимиту (числа трейсов или раундов), поэтому операция может быть больше;
 *     обычно это значит, что одно из значений разделяют слишком многие трейсы и ключ стоит пересмотреть
 * @param traces трейсы операции по времени начала, неизменяемая копия
 * @param partial часть сохранённых members уже недоступна после ordinary expiry и пропущена в traces
 * @param important хотя бы один доступный member является unexpired important trace; не выводится из partial
 * @param dataAsOf момент checkpoint проекции или {@code null}, если определение ещё не обрабатывалось
 */
public record BusinessOperationView(
        String definition,
        List<String> primaryValues,
        @Nullable Instant start,
        @Nullable Instant end,
        boolean hasErrors,
        boolean truncated,
        List<OperationTraceView> traces,
        boolean partial,
        boolean important,
        @Nullable Instant dataAsOf) {

    public BusinessOperationView {
        Objects.requireNonNull(definition, "definition");
        primaryValues = List.copyOf(primaryValues);
        traces = List.copyOf(traces);
    }

    /**
     * Один трейс операции.
     *
     * @param summary обзор трейса
     * @param linkingValues значения ключей определения на спанах этого трейса, связывающие его с остальными
     *     трейсами операции
     */
    public record OperationTraceView(TraceSummaryView summary, List<LinkingValue> linkingValues) {

        public OperationTraceView {
            Objects.requireNonNull(summary, "summary");
            linkingValues = List.copyOf(linkingValues);
        }
    }

    /**
     * Одно значение ключа определения на одном спане.
     *
     * @param key ключ корреляции
     * @param value значение
     * @param spanId спан, несущий значение, 16 шестнадцатеричных символов в нижнем регистре
     */
    public record LinkingValue(String key, String value, String spanId) {

        public LinkingValue {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(spanId, "spanId");
        }
    }
}
