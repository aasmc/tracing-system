package ru.aasmc.tracing.collector.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;

/** Хранилище правил важности и их упорядоченных критериев. */
public interface ImportantRuleRepository {

    List<ImportantTraceRule> findAll();

    Optional<ImportantTraceRule> findById(UUID id);

    void insert(ImportantTraceRule rule);

    /** Обновляет строку с ожидаемой версией и полностью заменяет критерии; {@code false} означает конфликт версии. */
    boolean update(ImportantTraceRule rule, long expectedVersion);

    /** Удаляет строку с ожидаемой версией; {@code false} означает отсутствие или конфликт версии. */
    boolean delete(UUID id, long expectedVersion);
}
