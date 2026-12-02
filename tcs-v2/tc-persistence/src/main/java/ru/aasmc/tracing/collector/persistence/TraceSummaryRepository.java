package ru.aasmc.tracing.collector.persistence;

import java.util.Collection;
import java.util.List;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;

/**
 * Вычисляет сводки трейсов по сохранённым спанам.
 *
 * <p>Сводка трейса — счётчики, границы времени, сервисы и корневой спан — агрегируется одним группирующим
 * запросом по всем его спанам, поэтому страница поиска или представление бизнес-операции стоят один запрос.
 * Агрегация следует тем же правилам, что {@link TraceSummary#of}: корень — самый ранний спан без родителя, а
 * если такого спана ещё не пришло или он уже удалён, его заменяет самый ранний спан.
 */
public interface TraceSummaryRepository {

    /**
     * Сводки заданных трейсов.
     *
     * @param traceIds трейсы для сводки, например одна страница поиска или трейсы одной бизнес-операции
     * @return по одной сводке на трейс, у которого есть хотя бы один сохранённый спан, в произвольном порядке;
     *     трейсы без спанов отсутствуют
     * @throws org.springframework.dao.DataAccessException при любой ошибке базы, включая таймаут оператора
     *     (SQLSTATE {@code 57014})
     */
    List<TraceSummary> summaries(Collection<TraceId> traceIds);
}
