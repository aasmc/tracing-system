package ru.aasmc.tracing.collector.query;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Трейсы, содержащие спан с запрошенным идентификатором. Идентификаторы спанов 64-битные и могут повторяться в
 * разных трейсах, поэтому совпадений может быть несколько: клиент открывает единственное сразу, а несколько
 * показывает списком.
 *
 * @param spanId запрошенный спан, 16 шестнадцатеричных символов в нижнем регистре
 * @param matches совпадения по времени начала спана, новые первыми, неизменяемая копия; пусто, если спана с
 *     таким идентификатором нет в окне хранения
 */
public record SpanMatches(String spanId, List<SpanMatch> matches) {

    public SpanMatches {
        Objects.requireNonNull(spanId, "spanId");
        matches = List.copyOf(matches);
    }

    /**
     * Одно совпадение.
     *
     * @param traceId трейс, которому принадлежит спан, 32 шестнадцатеричных символа в нижнем регистре
     * @param spanName имя спана
     * @param serviceName сервис, породивший спан
     * @param start время начала спана
     */
    public record SpanMatch(String traceId, String spanName, String serviceName, Instant start) {

        public SpanMatch {
            Objects.requireNonNull(traceId, "traceId");
            Objects.requireNonNull(spanName, "spanName");
            Objects.requireNonNull(serviceName, "serviceName");
            Objects.requireNonNull(start, "start");
        }
    }
}
