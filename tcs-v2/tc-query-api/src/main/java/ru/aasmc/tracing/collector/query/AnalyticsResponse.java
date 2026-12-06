package ru.aasmc.tracing.collector.query;

import java.time.Instant;
import java.util.List;

/** Единый snapshot всех включённых виджетов за один вычисленный на сервере период. */
public record AnalyticsResponse(
        String window,
        Instant from,
        Instant to,
        Instant dataAsOf,
        List<String> warnings,
        List<AnalyticsWidgetResult> results) {

    public AnalyticsResponse {
        warnings = List.copyOf(warnings);
        results = List.copyOf(results);
    }
}
