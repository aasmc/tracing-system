package ru.aasmc.tracing.collector.query;

import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Component;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsWidget;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.persistence.AttributeKeyRepository;

/** Проверки ссылок настроек на фактически существующие определения и индексируемые ключи. */
@Component
class SettingsValidation {

    private final BusinessOperationProperties definitions;
    private final AttributeKeyRepository attributeKeys;

    SettingsValidation(BusinessOperationProperties definitions, AttributeKeyRepository attributeKeys) {
        this.definitions = definitions;
        this.attributeKeys = attributeKeys;
    }

    void validate(AnalyticsWidget widget) {
        if (widget.metricType() == AnalyticsMetricType.OPERATIONS && widget.definitionName() != null) {
            String definition = widget.definitionName();
            if (definitions.definition(definition).isEmpty()) {
                throw new QueryViolationException(
                        QueryErrorCode.UNKNOWN_WIDGET_DEFINITION,
                        "no business operation definition named " + definition);
            }
        }
        Set<String> keys = new HashSet<>();
        widget.criteria().forEach(criterion -> keys.add(criterion.key()));
        if (widget.groupByKey() != null) {
            keys.add(widget.groupByKey());
        }
        validateKeys(keys);
    }

    void validate(ImportantTraceRule rule) {
        Set<String> keys = new HashSet<>();
        rule.criteria().forEach(criterion -> keys.add(criterion.key()));
        validateKeys(keys);
    }

    void validateKey(String key) {
        validateKeys(Set.of(key));
    }

    private void validateKeys(Set<String> keys) {
        if (keys.isEmpty()) {
            return;
        }
        Set<String> known = Set.copyOf(attributeKeys.keysSeen());
        for (String key : keys) {
            if (!known.contains(key)) {
                throw new QueryViolationException(
                        QueryErrorCode.UNKNOWN_ATTRIBUTE_KEY,
                        "attribute key is not indexed in the retained window: " + key);
            }
        }
    }
}
