package ru.aasmc.tracing.collector.persistence;

/** Общая ревизия настроек, по которой ingester перезагружает правила важности. */
public interface RuntimeSettingsRevisionRepository {

    /** Атомарно увеличивает единственную ревизию и возвращает новое значение. */
    long increment();

    /**
     * Текущее значение ревизии. Ingester читает его в транзакции пакета: совпадение с кэшированной ревизией
     * означает, что снимок правил актуален.
     */
    long current();
}
