package ru.aasmc.tracing.collector.opensearch.query;

import java.util.ArrayList;
import java.util.List;
import org.opensearch.client.opensearch._types.SortOrder;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Выполняет точное k-way пересечение DESC потоков. Максимальная текущая голова становится кандидатом; потоки с более
 * большими ID продвигаются вниз, а ID выдаётся только когда все головы равны. Исчерпание любого потока завершает
 * пересечение. Память ограничена страницами критериев, число результатов — запрошенным limit+1 вызывающего поиска.
 */
public final class IntersectingTraceIdStream {

    private final List<TraceIdCursorStream> streams;
    private final SortOrder order;

    public IntersectingTraceIdStream(List<TraceIdCursorStream> streams) {
        this(streams, SortOrder.Desc);
    }

    /** Создаёт точное пересечение в общем для всех курсоров направлении. */
    public IntersectingTraceIdStream(List<TraceIdCursorStream> streams, SortOrder order) {
        if (streams.isEmpty()) {
            throw new IllegalArgumentException("Trace ID intersection requires at least one stream");
        }
        this.streams = streams;
        this.order = order;
    }

    /** Возвращает не более limit общих ID без дублей, сохраняя глобальный DESC порядок. */
    public List<TraceId> nextPage(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Trace ID intersection limit must be positive");
        }
        List<TraceId> result = new ArrayList<>(limit);
        while (result.size() < limit) {
            TraceId candidate = candidate();
            if (candidate == null) {
                break;
            }
            boolean allEqual = true;
            for (TraceIdCursorStream stream : streams) {
                while (stream.peek() != null && isAfter(stream.peek(), candidate)) {
                    stream.next();
                }
                if (!candidate.equals(stream.peek())) {
                    allEqual = false;
                }
            }
            for (TraceIdCursorStream stream : streams) {
                if (candidate.equals(stream.peek())) {
                    stream.next();
                }
            }
            if (allEqual) {
                result.add(candidate);
            }
        }
        return List.copyOf(result);
    }

    private TraceId candidate() {
        TraceId candidate = null;
        for (TraceIdCursorStream stream : streams) {
            TraceId head = stream.peek();
            if (head == null) {
                return null;
            }
            if (candidate == null || isAfter(head, candidate)) {
                candidate = head;
            }
        }
        return candidate;
    }

    private boolean isAfter(TraceId value, TraceId cursor) {
        int comparison = value.compareTo(cursor);
        return order == SortOrder.Desc ? comparison > 0 : comparison < 0;
    }
}
