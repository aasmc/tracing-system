package ru.aasmc.tracing.collector.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsWidget;

/** Хранилище аналитических виджетов и их упорядоченных критериев. */
public interface AnalyticsWidgetRepository {

    List<AnalyticsWidget> findAll();

    Optional<AnalyticsWidget> findById(UUID id);

    void insert(AnalyticsWidget widget);

    /** Обновляет строку с ожидаемой версией и полностью заменяет критерии; {@code false} означает конфликт версии. */
    boolean update(AnalyticsWidget widget, long expectedVersion);

    /** Удаляет строку с ожидаемой версией; {@code false} означает отсутствие или конфликт версии. */
    boolean delete(UUID id, long expectedVersion);
}
