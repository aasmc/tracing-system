package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Ищет трейсы по значениям атрибутов через индекс атрибутов трейсов. */
public interface AttributeSearchRepository {

    /**
     * Первая страница трейсов, имеющих каждый из критериев, новые совпадения первыми.
     *
     * <p>Трейс совпадает, если его спаны вместе несут значение каждого критерия; его ключ сортировки — наименьшее
     * время начала среди подошедших спанов. Каждый критерий — диапазонное сканирование индекса по его ключу и
     * значению. Граница по времени приёма отсекает партиции: спан экспортируется после своего завершения, поэтому
     * принят не раньше, чем начался, с точностью до расхождения часов между продюсером и брокером.
     *
     * @param criteria критерии «ключ-значение», не пусто; трейс должен совпасть по всем; повторы считаются один раз
     * @param receivedFrom нижняя граница времени приёма: начало окна поиска минус допуск на расхождение часов
     * @param from наиболее раннее время начала подошедшего спана, включительно
     * @param to время начала, исключительно
     * @param limit наибольшее число возвращаемых трейсов, положительное; вызывающий просит на один больше размера
     *     страницы, поэтому полный результат говорит ему, что есть следующая страница
     * @return страница, упорядоченная по времени совпадения и затем по идентификатору трейса, оба по убыванию
     * @throws org.springframework.dao.DataAccessException с SQLSTATE {@code 57014}, если таймаут оператора оборвал
     *     неселективный поиск; вызывающий сообщает о нём как о таймауте запроса
     */
    List<TraceMatch> matchingTraces(
            Collection<KeyValue> criteria, Instant receivedFrom, Instant from, Instant to, int limit);

    /**
     * Страница трейсов, имеющих каждый из критериев, следующая за {@code cursor}, новые совпадения первыми.
     *
     * <p>Совпадение, границы и упорядочение — в точности как у перегрузки первой страницы; возвращаются только
     * трейсы после строки курсора.
     *
     * @param criteria критерии «ключ-значение», не пусто; трейс должен совпасть по всем; повторы считаются один раз
     * @param receivedFrom нижняя граница времени приёма: начало окна поиска минус допуск на расхождение часов
     * @param from наиболее раннее время начала подошедшего спана, включительно
     * @param to время начала, исключительно
     * @param cursor последняя строка предыдущей страницы, не {@code null}
     * @param limit наибольшее число возвращаемых трейсов, положительное
     * @return страница, упорядоченная по времени совпадения и затем по идентификатору трейса, оба по убыванию;
     *     пусто, если курсор стоял на последней странице
     * @throws org.springframework.dao.DataAccessException с SQLSTATE {@code 57014}, если таймаут оператора оборвал
     *     неселективный поиск; вызывающий сообщает о нём как о таймауте запроса
     */
    List<TraceMatch> matchingTraces(
            Collection<KeyValue> criteria,
            Instant receivedFrom,
            Instant from,
            Instant to,
            SearchCursor cursor,
            int limit);

    /**
     * Где закончилась предыдущая страница: её последняя строка.
     *
     * @param matchedAt время совпадения строки
     * @param traceId трейс строки, разрешает равенство времён совпадения
     */
    record SearchCursor(Instant matchedAt, TraceId traceId) {

        public SearchCursor {
            Objects.requireNonNull(matchedAt, "matchedAt");
            Objects.requireNonNull(traceId, "traceId");
        }
    }

    /**
     * Один совпавший трейс.
     *
     * @param traceId трейс
     * @param matchedAt наименьшее время начала среди спанов, совпавших по всем критериям
     */
    record TraceMatch(TraceId traceId, Instant matchedAt) {

        public TraceMatch {
            Objects.requireNonNull(traceId, "traceId");
            Objects.requireNonNull(matchedAt, "matchedAt");
        }
    }
}
