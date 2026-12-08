package ru.aasmc.tracing.collector.opensearch.settings;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.opensearch.client.opensearch.OpenSearchClient;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.persistence.ImportantRuleRepository;

/** OpenSearch-адаптер правил: один документ на правило, deterministic create и CAS для update/delete. */
public final class OpenSearchImportantRuleRepository
        implements ImportantRuleRepository, ImportantRulesSnapshotStrategy {

    private static final int DEFAULT_PAGE_SIZE = 100;

    private final OpenSearchSettingsStore store;

    /** Создаёт адаптер со страницей из ста правил для bounded PIT-чтения. */
    public OpenSearchImportantRuleRepository(OpenSearchClient client, OpenSearchQueryExecutor executor, String prefix) {
        this(client, executor, prefix, DEFAULT_PAGE_SIZE);
    }

    /** Создаёт адаптер с явной границей страницы; маленькие страницы используются функциональными тестами paging. */
    public OpenSearchImportantRuleRepository(
            OpenSearchClient client, OpenSearchQueryExecutor executor, String prefix, int pageSize) {
        store = new OpenSearchSettingsStore(client, executor, prefix, pageSize);
    }

    /** Возвращает все правила одного PIT snapshot в порядке name,id. */
    @Override
    public List<ImportantTraceRule> findAll() {
        return store.list(SettingsDocuments.RULE_KIND, List.of("name", "id"), SettingsDocuments::rule);
    }

    /** Читает правило realtime, поэтому freshly created/updated документ доступен до поискового refresh. */
    @Override
    public Optional<ImportantTraceRule> findById(UUID id) {
        return store.get(SettingsDocuments.RULE_KIND, id).map(snapshot -> SettingsDocuments.rule(snapshot.source()));
    }

    /** Выполняет deterministic create с refresh=wait_for; duplicate ID отклоняется как DuplicateKeyException. */
    @Override
    public void insert(ImportantTraceRule rule) {
        store.create(SettingsDocuments.RULE_KIND, rule.id(), SettingsDocuments.rule(rule));
    }

    /** Полностью заменяет документ только при совпадении ожидаемой domain version и realtime seq/term. */
    @Override
    public boolean update(ImportantTraceRule rule, long expectedVersion) {
        return store.update(SettingsDocuments.RULE_KIND, rule.id(), expectedVersion, SettingsDocuments.rule(rule));
    }

    /** Удаляет правило с refresh=wait_for; false означает missing или stale domain/CAS version. */
    @Override
    public boolean delete(UUID id, long expectedVersion) {
        return store.delete(SettingsDocuments.RULE_KIND, id, expectedVersion);
    }

    /** Каждый вызов создаёт новый полный PIT snapshot без revision shortcut. */
    @Override
    public List<ImportantTraceRule> loadSnapshot() {
        return findAll();
    }
}
