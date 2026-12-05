package ru.aasmc.tracing.collector.query;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;

/** Сохранённое правило важности со сроком ISO-8601 и версией для последующих mutation. */
public record ImportantRuleResponse(
        UUID id,
        String name,
        Duration retention,
        boolean enabled,
        long version,
        Instant createdAt,
        Instant updatedAt,
        List<AttributeCriterion> criteria) {

    public ImportantRuleResponse {
        criteria = List.copyOf(criteria);
    }

    static ImportantRuleResponse from(ImportantTraceRule rule) {
        return new ImportantRuleResponse(
                rule.id(),
                rule.name(),
                rule.retention().duration(),
                rule.enabled(),
                rule.version(),
                rule.createdAt(),
                rule.updatedAt(),
                rule.criteria().stream().map(AttributeCriterion::from).toList());
    }
}
