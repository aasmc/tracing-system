package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Читает ordinary и важные трейсы. Адаптер маршрутизации выбирает important только по живой строке registry,
 * поэтому обе копии в первый час не складываются, а после ordinary expiry важный трейс остаётся доступным.
 *
 * <p>Чтения идут с реплики с таймаутом оператора на транзакцию. Каждый поиск — по идентификатору трейса или
 * спана, поэтому это сканирование индекса по нескольким партициям окна хранения, а не по всей таблице.
 */
public interface TraceReader {

    /**
     * Спаны одного трейса из всех партиций, упорядоченные по времени начала, а при равенстве — по идентификатору
     * спана в беззнаковом порядке.
     *
     * @param traceId трейс
     * @param limit наибольшее число возвращаемых спанов, положительное; вызывающий просит на один больше, чем
     *     покажет, поэтому полный результат говорит ему, что представление трейса обрезано
     * @return спаны, каждый заполнен полностью; пусто, если трейс неизвестен или уже удалён по сроку хранения
     * @throws org.springframework.dao.DataAccessException при любой ошибке базы, включая таймаут оператора
     *     (SQLSTATE {@code 57014})
     */
    List<SpanRow> spans(TraceId traceId, int limit);

    /**
     * Ресурсы с заданными хешами.
     *
     * <p>Хеш без строки — например, после ручной чистки — просто отсутствует в результате, поэтому представление
     * трейса деградирует до «ресурс недоступен», а не падает.
     *
     * @param hashes хеши ресурсов, на которые ссылаются просматриваемые спаны
     * @return найденные ресурсы в произвольном порядке; их {@link ResourceRow#seenAt()} равен {@code null},
     *     потому что чтение его не выбирает
     * @throws org.springframework.dao.DataAccessException при любой ошибке базы
     */
    List<ResourceRow> resources(Collection<ResourceHash> hashes);

    /**
     * Трейсы, содержащие спан с заданным идентификатором, новые первыми.
     *
     * <p>Идентификаторы спанов 64-битные и могут повторяться в разных трейсах, поэтому ответ может содержать
     * несколько совпадений; вызывающий открывает единственное сразу, а несколько показывает списком.
     *
     * @param spanId идентификатор спана
     * @param limit наибольшее число возвращаемых совпадений, положительное
     * @return до {@code limit} совпадений, упорядоченных по времени начала спана, новые первыми; пусто, если
     *     спана с таким идентификатором нет
     * @throws org.springframework.dao.DataAccessException при любой ошибке базы
     */
    List<SpanMatch> tracesContainingSpan(SpanId spanId, int limit);

    /**
     * Один найденный по идентификатору спан.
     *
     * @param traceId трейс, которому принадлежит спан
     * @param spanName имя спана
     * @param serviceName сервис, породивший спан
     * @param start время начала спана
     */
    record SpanMatch(TraceId traceId, String spanName, String serviceName, Instant start) {

        public SpanMatch {
            Objects.requireNonNull(traceId, "traceId");
            Objects.requireNonNull(spanName, "spanName");
            Objects.requireNonNull(serviceName, "serviceName");
            Objects.requireNonNull(start, "start");
        }
    }
}
