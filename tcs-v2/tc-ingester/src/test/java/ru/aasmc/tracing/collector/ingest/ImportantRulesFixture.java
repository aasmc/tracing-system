package ru.aasmc.tracing.collector.ingest;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRetention;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.persistence.ImportantRuleRepository;

/** Создаёт и изменяет правила через боевой OpenSearch-репозиторий без отдельной revision mutation. */
final class ImportantRulesFixture {

    private ImportantRulesFixture() {}

    static ImportantTraceRule insertRule(
            ImportantRuleRepository repository, String name, Duration retention, KeyValue... criteria) {
        ImportantTraceRule rule = new ImportantTraceRule(
                UUID.randomUUID(),
                name,
                new ImportantTraceRetention(retention),
                true,
                1L,
                Instant.now(),
                Instant.now(),
                List.of(criteria));
        repository.insert(rule);
        return rule;
    }

    static ImportantTraceRule insertDisabledRule(
            ImportantRuleRepository repository, String name, Duration retention, KeyValue... criteria) {
        ImportantTraceRule rule = new ImportantTraceRule(
                UUID.randomUUID(),
                name,
                new ImportantTraceRetention(retention),
                false,
                1L,
                Instant.now(),
                Instant.now(),
                List.of(criteria));
        repository.insert(rule);
        return rule;
    }

    /** Обновляет правило с новой версией (optimistic locking), как это делает сервис настроек. */
    static ImportantTraceRule updateRule(
            ImportantRuleRepository repository, ImportantTraceRule rule, boolean enabled, Duration retention) {
        return updateRuleCriteria(
                repository, rule, enabled, retention, rule.criteria().toArray(KeyValue[]::new));
    }

    /** Обновляет правило с новыми критериями и новой версией — сценарий изменения правила посреди backfill. */
    static ImportantTraceRule updateRuleCriteria(
            ImportantRuleRepository repository,
            ImportantTraceRule rule,
            boolean enabled,
            Duration retention,
            KeyValue... criteria) {
        ImportantTraceRule updated = new ImportantTraceRule(
                rule.id(),
                rule.name(),
                new ImportantTraceRetention(retention),
                enabled,
                rule.version() + 1,
                rule.createdAt(),
                Instant.now(),
                List.of(criteria));
        if (!repository.update(updated, rule.version())) {
            throw new IllegalStateException("rule version conflict");
        }
        return updated;
    }

    static void deleteRule(ImportantRuleRepository repository, ImportantTraceRule rule) {
        if (!repository.delete(rule.id(), rule.version())) {
            throw new IllegalStateException("rule version conflict");
        }
    }
}
