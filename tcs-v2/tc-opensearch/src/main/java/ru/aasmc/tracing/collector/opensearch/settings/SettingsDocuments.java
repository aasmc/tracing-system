package ru.aasmc.tracing.collector.opensearch.settings;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsWidget;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRetention;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Сохраняет каждую настройку и её критерии одним JSON-документом без потери порядка и точности времени. */
final class SettingsDocuments {

    static final String RULE_KIND = "important_rule";
    static final String WIDGET_KIND = "analytics_widget";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private SettingsDocuments() {}

    /** Кодирует правило; ISO-8601 сохраняет наносекунды, поддерживаемые mapping date_nanos. */
    static ObjectNode rule(ImportantTraceRule rule) {
        ObjectNode source = common(
                RULE_KIND,
                rule.id(),
                rule.name(),
                rule.enabled(),
                rule.version(),
                rule.createdAt(),
                rule.updatedAt(),
                rule.criteria());
        source.put("retention_seconds", rule.retention().toSeconds());
        return source;
    }

    /** Восстанавливает правило из массива критериев в исходном порядке. */
    static ImportantTraceRule rule(JsonNode source) {
        return new ImportantTraceRule(
                id(source),
                source.get("name").stringValue(),
                new ImportantTraceRetention(
                        Duration.ofSeconds(source.get("retention_seconds").longValue())),
                source.get("enabled").booleanValue(),
                source.get("version").longValue(),
                Instant.parse(source.get("created_at").stringValue()),
                Instant.parse(source.get("updated_at").stringValue()),
                criteria(source));
    }

    /** Кодирует виджет, включая nullable definition/group-by, чтобы документ полностью заменял прежнее состояние. */
    static ObjectNode widget(AnalyticsWidget widget) {
        ObjectNode source = common(
                WIDGET_KIND,
                widget.id(),
                widget.name(),
                widget.enabled(),
                widget.version(),
                widget.createdAt(),
                widget.updatedAt(),
                widget.criteria());
        source.put("metric_type", widget.metricType().name());
        nullable(source, "definition_name", widget.definitionName());
        nullable(source, "group_by_key", widget.groupByKey());
        source.put("position", widget.position());
        return source;
    }

    /** Восстанавливает виджет из одного документа без отдельного чтения таблицы критериев. */
    static AnalyticsWidget widget(JsonNode source) {
        return new AnalyticsWidget(
                id(source),
                source.get("name").stringValue(),
                AnalyticsMetricType.valueOf(source.get("metric_type").stringValue()),
                nullable(source.get("definition_name")),
                nullable(source.get("group_by_key")),
                source.get("position").intValue(),
                source.get("enabled").booleanValue(),
                source.get("version").longValue(),
                Instant.parse(source.get("created_at").stringValue()),
                Instant.parse(source.get("updated_at").stringValue()),
                criteria(source));
    }

    private static ObjectNode common(
            String kind,
            UUID id,
            String name,
            boolean enabled,
            long version,
            Instant createdAt,
            Instant updatedAt,
            List<KeyValue> criteria) {
        ObjectNode source = JSON.createObjectNode();
        source.put("schema_version", 1);
        source.put("kind", kind);
        source.put("id", id.toString());
        source.put("name", name);
        source.put("enabled", enabled);
        source.put("version", version);
        source.put("created_at", createdAt.toString());
        source.put("updated_at", updatedAt.toString());
        ArrayNode encoded = source.putArray("criteria");
        for (int position = 0; position < criteria.size(); position++) {
            KeyValue criterion = criteria.get(position);
            ObjectNode item = encoded.addObject();
            item.put("position", position);
            item.put("key", criterion.key());
            item.put("value", criterion.value());
        }
        return source;
    }

    private static UUID id(JsonNode source) {
        return UUID.fromString(source.get("id").stringValue());
    }

    private static List<KeyValue> criteria(JsonNode source) {
        List<KeyValue> result = new ArrayList<>();
        JsonNode criteria = source.get("criteria");
        for (int position = 0; position < criteria.size(); position++) {
            JsonNode criterion = criteria.get(position);
            if (criterion.get("position").intValue() != position) {
                throw new IllegalStateException("Settings criteria positions do not match their stored order");
            }
            result.add(new KeyValue(
                    criterion.get("key").stringValue(), criterion.get("value").stringValue()));
        }
        return List.copyOf(result);
    }

    private static void nullable(ObjectNode source, String field, @Nullable String value) {
        if (value == null) {
            source.putNull(field);
        } else {
            source.put(field, value);
        }
    }

    private static @Nullable String nullable(@Nullable JsonNode value) {
        return value == null || value.isNull() ? null : value.stringValue();
    }
}
