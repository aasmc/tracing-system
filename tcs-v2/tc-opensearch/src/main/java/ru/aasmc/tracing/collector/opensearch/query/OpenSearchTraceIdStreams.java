package ru.aasmc.tracing.collector.opensearch.query;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Открывает bounded intersection ordinary и important адаптерам, не раскрывая внутреннее состояние курсоров. */
public final class OpenSearchTraceIdStreams {

    private OpenSearchTraceIdStreams() {}

    /**
     * Пересекает независимые composite-потоки в одной PIT. Память ограничена числом фильтров и размером страницы,
     * результат — запрошенным limit. Направление едино для начального cursor, всех страниц и возвращаемых ID.
     *
     * @param session общая сессия бизнес-чтения или одной backfill-страницы
     * @param filters непустой список точных фильтров, по одному на курсор
     * @param afterTraceId публичный keyset cursor или {@code null} для первой страницы
     * @param pageSize наибольший размер каждой composite-страницы
     * @param limit наибольшее число общих trace ID
     * @param order DESC для API и ASC для возобновляемого backfill
     * @return точная страница общих trace ID без материализации всех совпадений
     */
    public static List<TraceId> intersect(
            OpenSearchReadSession session,
            List<Query> filters,
            @Nullable TraceId afterTraceId,
            int pageSize,
            int limit,
            SortOrder order) {
        List<TraceIdCursorStream> streams = filters.stream()
                .map(filter -> new TraceIdCursorStream(session, filter, afterTraceId, pageSize, order))
                .toList();
        return new IntersectingTraceIdStream(streams, order).nextPage(limit);
    }
}
