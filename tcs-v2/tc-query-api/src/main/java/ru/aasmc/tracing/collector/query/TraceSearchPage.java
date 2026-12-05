package ru.aasmc.tracing.collector.query;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Одна страница поиска трейсов по атрибутам.
 *
 * @param traces сводки найденных трейсов по убыванию trace ID, неизменяемая копия
 * @param nextCursor непрозрачный курсор следующей страницы или {@code null}, если страница последняя
 */
public record TraceSearchPage(
        List<TraceSummaryView> traces, @Nullable String nextCursor) {

    public TraceSearchPage {
        traces = List.copyOf(traces);
    }
}
