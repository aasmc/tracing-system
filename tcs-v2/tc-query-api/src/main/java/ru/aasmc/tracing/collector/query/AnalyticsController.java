package ru.aasmc.tracing.collector.query;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read-only аналитика и подсказки значений; сохранённые CRUD остаются в settings controller. */
@RestController
@RequestMapping("/api/v2/analytics")
class AnalyticsController {

    private final AnalyticsService analytics;

    AnalyticsController(AnalyticsService analytics) {
        this.analytics = analytics;
    }

    @GetMapping
    AnalyticsResponse aggregate(@RequestParam(required = false) @Nullable String window) {
        return analytics.aggregate(window);
    }

    @GetMapping("/attribute-values")
    List<String> attributeValues(
            @RequestParam String key,
            @RequestParam(required = false) @Nullable String prefix,
            @RequestParam(required = false) @Nullable Integer limit) {
        return analytics.attributeValues(key, prefix, limit);
    }
}
