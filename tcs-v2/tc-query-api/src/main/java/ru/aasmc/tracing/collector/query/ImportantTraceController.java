package ru.aasmc.tracing.collector.query;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Important trace pages и stats доступны с обычным read scope и не включают ordinary строки. */
@RestController
@RequestMapping("/api/v2/important-traces")
class ImportantTraceController {

    private final ImportantTraceService important;

    ImportantTraceController(ImportantTraceService important) {
        this.important = important;
    }

    @GetMapping
    TraceSearchPage search(
            HttpServletRequest request,
            @RequestParam(required = false) @Nullable String from,
            @RequestParam(required = false) @Nullable String to,
            @RequestParam(required = false) @Nullable Integer limit,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(required = false) @Nullable UUID ruleId,
            @RequestParam(defaultValue = "false") boolean errorsOnly) {
        return important.search(AttributeParameters.read(request), from, to, limit, cursor, ruleId, errorsOnly);
    }

    @GetMapping("/stats")
    ImportantTraceStatsResponse stats(
            @RequestParam(required = false) @Nullable String window,
            @RequestParam(required = false) @Nullable UUID ruleId,
            @RequestParam(defaultValue = "false") boolean errorsOnly) {
        return important.stats(window, ruleId, errorsOnly);
    }
}
