package ru.aasmc.tracing.collector.query;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URI;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Окна аналитики и CRUD глобальных виджетов; mutation защищены admin scope в security filter chain. */
@RestController
@RequestMapping("/api/v2/analytics")
class AnalyticsSettingsController {

    private final AnalyticsSettingsService widgets;
    private final AnalyticsQueryProperties analytics;

    AnalyticsSettingsController(AnalyticsSettingsService widgets, AnalyticsQueryProperties analytics) {
        this.widgets = widgets;
        this.analytics = analytics;
    }

    @GetMapping("/options")
    AnalyticsOptionsResponse options() {
        return AnalyticsOptionsResponse.from(analytics);
    }

    @GetMapping("/widgets")
    List<AnalyticsWidgetResponse> widgets() {
        return widgets.list();
    }

    @PostMapping("/widgets")
    @ResponseStatus(HttpStatus.CREATED)
    ResponseEntity<AnalyticsWidgetResponse> create(@RequestBody AnalyticsWidgetCreateRequest request) {
        AnalyticsWidgetResponse created = widgets.create(request);
        return ResponseEntity.created(URI.create("/api/v2/analytics/widgets/" + created.id()))
                .body(created);
    }

    @PutMapping("/widgets/{id}")
    AnalyticsWidgetResponse update(
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String id,
            @RequestBody AnalyticsWidgetUpdateRequest request) {
        return widgets.update(SettingsIds.parse(id), request);
    }

    @DeleteMapping("/widgets/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    ResponseEntity<Void> delete(
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String id,
            @RequestParam long version) {
        widgets.delete(SettingsIds.parse(id), version);
        return ResponseEntity.noContent().build();
    }
}
