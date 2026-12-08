package ru.aasmc.tracing.collector.opensearch.query;

import java.util.ArrayList;
import java.util.List;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Выполняет точное k-way пересечение DESC потоков. Максимальная текущая голова становится кандидатом; потоки с более
 * большими ID продвигаются вниз, а ID выдаётся только когда все головы равны. Исчерпание любого потока завершает
 * пересечение. Память ограничена страницами критериев, число результатов — запрошенным limit+1 вызывающего поиска.
 */
final class IntersectingTraceIdStream {

    private final List<TraceIdCursorStream> streams;

    IntersectingTraceIdStream(List<TraceIdCursorStream> streams) {
        if (streams.isEmpty()) {
            throw new IllegalArgumentException("Trace ID intersection requires at least one stream");
        }
        this.streams = streams;
    }

    /** Возвращает не более limit общих ID без дублей, сохраняя глобальный DESC порядок. */
    List<TraceId> nextPage(int limit) {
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
                while (stream.peek() != null && stream.peek().compareTo(candidate) > 0) {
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
            if (candidate == null || head.compareTo(candidate) > 0) {
                candidate = head;
            }
        }
        return candidate;
    }
}
