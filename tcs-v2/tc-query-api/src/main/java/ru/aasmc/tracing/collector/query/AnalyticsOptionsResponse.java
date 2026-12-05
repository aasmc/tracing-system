package ru.aasmc.tracing.collector.query;

import java.time.Duration;
import java.util.List;

/** Публичные ограничения периодов аналитики; все длительности представлены строками ISO-8601. */
public record AnalyticsOptionsResponse(
        String defaultWindow,
        String maxWindow,
        List<String> windowPresets,
        String importantDefaultWindow,
        String importantMaxWindow,
        List<String> importantWindowPresets) {

    public AnalyticsOptionsResponse {
        windowPresets = List.copyOf(windowPresets);
        importantWindowPresets = List.copyOf(importantWindowPresets);
    }

    static AnalyticsOptionsResponse from(AnalyticsQueryProperties properties) {
        return new AnalyticsOptionsResponse(
                iso(properties.defaultWindow()),
                iso(properties.maxWindow()),
                iso(properties.windowPresets()),
                iso(properties.importantDefaultWindow()),
                iso(properties.importantMaxWindow()),
                iso(properties.importantWindowPresets()));
    }

    private static List<String> iso(List<Duration> durations) {
        return durations.stream().map(Duration::toString).toList();
    }

    private static String iso(Duration duration) {
        return duration.toString();
    }
}
