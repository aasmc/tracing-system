package ru.aasmc.tracing.collector.opensearch.settings;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.opensearch.client.opensearch.OpenSearchClient;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsWidget;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.persistence.AnalyticsWidgetRepository;

/** OpenSearch-адаптер виджетов с одним документом на виджет и независимым от правил CAS/version состоянием. */
public final class OpenSearchAnalyticsWidgetRepository implements AnalyticsWidgetRepository {

    private static final int DEFAULT_PAGE_SIZE = 100;

    private final OpenSearchSettingsStore store;

    /** Создаёт адаптер со страницей из ста виджетов для bounded PIT-чтения. */
    public OpenSearchAnalyticsWidgetRepository(
            OpenSearchClient client, OpenSearchQueryExecutor executor, String prefix) {
        this(client, executor, prefix, DEFAULT_PAGE_SIZE);
    }

    /** Создаёт адаптер с явной границей страницы для функциональных проверок и production wiring. */
    public OpenSearchAnalyticsWidgetRepository(
            OpenSearchClient client, OpenSearchQueryExecutor executor, String prefix, int pageSize) {
        store = new OpenSearchSettingsStore(client, executor, prefix, pageSize);
    }

    /** Возвращает все виджеты одного PIT snapshot в порядке position,id. */
    @Override
    public List<AnalyticsWidget> findAll() {
        return store.list(SettingsDocuments.WIDGET_KIND, List.of("position", "id"), SettingsDocuments::widget);
    }

    /** Читает виджет realtime по namespace analytics_widget, исключающем коллизию с таким же UUID правила. */
    @Override
    public Optional<AnalyticsWidget> findById(UUID id) {
        return store.get(SettingsDocuments.WIDGET_KIND, id)
                .map(snapshot -> SettingsDocuments.widget(snapshot.source()));
    }

    /** Выполняет deterministic create с refresh=wait_for и никогда не перезаписывает существующий ID. */
    @Override
    public void insert(AnalyticsWidget widget) {
        store.create(SettingsDocuments.WIDGET_KIND, widget.id(), SettingsDocuments.widget(widget));
    }

    /** Полностью заменяет виджет только при совпадении ожидаемой domain version и realtime seq/term. */
    @Override
    public boolean update(AnalyticsWidget widget, long expectedVersion) {
        return store.update(
                SettingsDocuments.WIDGET_KIND, widget.id(), expectedVersion, SettingsDocuments.widget(widget));
    }

    /** Удаляет виджет с refresh=wait_for; false означает missing или stale domain/CAS version. */
    @Override
    public boolean delete(UUID id, long expectedVersion) {
        return store.delete(SettingsDocuments.WIDGET_KIND, id, expectedVersion);
    }
}
