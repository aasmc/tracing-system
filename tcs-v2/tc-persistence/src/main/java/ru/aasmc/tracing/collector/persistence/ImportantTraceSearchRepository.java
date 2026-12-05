package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Постраничный important search и агрегаты по живому registry. */
public interface ImportantTraceSearchRepository {

    /**
     * Страница по убыванию неизменного trace ID; {@code afterTraceId = null} означает первую страницу. Истёкшие
     * строки исключаются, attribute criteria объединяются через AND даже при совпадениях в разных спанах.
     */
    List<TraceId> search(ImportantTraceFilter filter, Instant now, @Nullable TraceId afterTraceId, int limit);

    ImportantTraceStats stats(ImportantTraceStatsFilter filter, Instant now);
}
