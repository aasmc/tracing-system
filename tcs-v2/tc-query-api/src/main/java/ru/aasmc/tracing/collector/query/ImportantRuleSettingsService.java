package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRetention;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.persistence.ImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.RuntimeSettingsRevisionRepository;

/** Транзакционные настройки правил; каждая успешная mutation увеличивает общую revision в той же транзакции. */
@Service
class ImportantRuleSettingsService {

    private final ImportantRuleRepository rules;
    private final RuntimeSettingsRevisionRepository revisions;
    private final SettingsValidation validation;
    private final Clock clock;

    ImportantRuleSettingsService(
            ImportantRuleRepository rules,
            RuntimeSettingsRevisionRepository revisions,
            SettingsValidation validation,
            Clock clock) {
        this.rules = rules;
        this.revisions = revisions;
        this.validation = validation;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    List<ImportantRuleResponse> list() {
        return rules.findAll().stream().map(ImportantRuleResponse::from).toList();
    }

    @Transactional
    ImportantRuleResponse create(ImportantRuleCreateRequest request) {
        Instant now = clock.instant();
        ImportantTraceRule rule = new ImportantTraceRule(
                UUID.randomUUID(),
                request.name(),
                new ImportantTraceRetention(request.retention()),
                request.enabled(),
                1,
                now,
                now,
                criteria(request.criteria()));
        validation.validate(rule);
        rules.insert(rule);
        revisions.increment();
        return ImportantRuleResponse.from(rule);
    }

    @Transactional
    ImportantRuleResponse update(UUID id, ImportantRuleUpdateRequest request) {
        ImportantTraceRule existing = rules.findById(id).orElseThrow(() -> notFound(id));
        if (existing.version() != request.version()) {
            throw conflict(id);
        }
        ImportantTraceRule rule = new ImportantTraceRule(
                id,
                request.name(),
                new ImportantTraceRetention(request.retention()),
                request.enabled(),
                existing.version() + 1,
                existing.createdAt(),
                clock.instant(),
                criteria(request.criteria()));
        validation.validate(rule);
        if (!rules.update(rule, request.version())) {
            throw conflict(id);
        }
        revisions.increment();
        return ImportantRuleResponse.from(rule);
    }

    @Transactional
    void delete(UUID id, long expectedVersion) {
        if (rules.delete(id, expectedVersion)) {
            revisions.increment();
            return;
        }
        if (rules.findById(id).isPresent()) {
            throw conflict(id);
        }
        throw notFound(id);
    }

    private static List<KeyValue> criteria(List<AttributeCriterion> criteria) {
        return criteria.stream().map(AttributeCriterion::toDomain).toList();
    }

    private static QueryViolationException conflict(UUID id) {
        return new QueryViolationException(
                QueryErrorCode.SETTINGS_VERSION_CONFLICT, "important rule was concurrently changed: " + id);
    }

    private static QueryViolationException notFound(UUID id) {
        return new QueryViolationException(QueryErrorCode.IMPORTANT_RULE_NOT_FOUND, "important rule not found: " + id);
    }
}
