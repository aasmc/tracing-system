package ru.aasmc.tracing.collector.ingest;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRetention;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.persistence.ImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.RuntimeSettingsRevisionRepository;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Создание и изменение правил важности в тестах через боевой репозиторий под ролью {@code tc_query} — так же,
 * как это делает query-api. Каждое изменение увеличивает общую ревизию настроек, как это делает сервис
 * настроек: без неё кэш правил ingester'а не узнает об изменении. После каждой операции роль возвращается
 * к {@code tc_ingester}.
 */
final class ImportantRulesFixture {

    private ImportantRulesFixture() {}

    static ImportantTraceRule insertRule(
            ImportantRuleRepository repository,
            RuntimeSettingsRevisionRepository revision,
            String name,
            Duration retention,
            KeyValue... criteria) {
        ImportantTraceRule rule = new ImportantTraceRule(
                UUID.randomUUID(),
                name,
                new ImportantTraceRetention(retention),
                true,
                1L,
                Instant.now(),
                Instant.now(),
                List.of(criteria));
        asQuery(() -> {
            repository.insert(rule);
            revision.increment();
        });
        return rule;
    }

    static ImportantTraceRule insertDisabledRule(
            ImportantRuleRepository repository,
            RuntimeSettingsRevisionRepository revision,
            String name,
            Duration retention,
            KeyValue... criteria) {
        ImportantTraceRule rule = new ImportantTraceRule(
                UUID.randomUUID(),
                name,
                new ImportantTraceRetention(retention),
                false,
                1L,
                Instant.now(),
                Instant.now(),
                List.of(criteria));
        asQuery(() -> {
            repository.insert(rule);
            revision.increment();
        });
        return rule;
    }

    /** Обновляет правило с новой версией (optimistic locking), как это делает сервис настроек. */
    static ImportantTraceRule updateRule(
            ImportantRuleRepository repository,
            RuntimeSettingsRevisionRepository revision,
            ImportantTraceRule rule,
            boolean enabled,
            Duration retention) {
        return updateRuleCriteria(
                repository, revision, rule, enabled, retention, rule.criteria().toArray(KeyValue[]::new));
    }

    /** Обновляет правило с новыми критериями и новой версией — сценарий изменения правила посреди backfill. */
    static ImportantTraceRule updateRuleCriteria(
            ImportantRuleRepository repository,
            RuntimeSettingsRevisionRepository revision,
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
        asQuery(() -> {
            if (!repository.update(updated, rule.version())) {
                throw new IllegalStateException("rule version conflict");
            }
            revision.increment();
        });
        return updated;
    }

    static void deleteRule(
            ImportantRuleRepository repository, RuntimeSettingsRevisionRepository revision, ImportantTraceRule rule) {
        asQuery(() -> {
            if (!repository.delete(rule.id(), rule.version())) {
                throw new IllegalStateException("rule version conflict");
            }
            revision.increment();
        });
    }

    private static void asQuery(Runnable action) {
        TestRoles.asQuery();
        try {
            action.run();
        } finally {
            TestRoles.asIngester();
        }
    }
}
