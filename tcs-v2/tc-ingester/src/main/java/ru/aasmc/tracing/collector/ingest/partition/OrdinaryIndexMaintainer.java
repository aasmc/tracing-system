package ru.aasmc.tracing.collector.ingest.partition;

/**
 * Единый запуск ordinary maintenance для JDBC-контрактных тестов и OpenSearch production-конфигурации. Startup,
 * scheduler и Kafka listener зависят только от этих двух операций, а не от конкретного хранилища. Реализация сама
 * отвечает за идемпотентность ensure и за координацию destructive действий.
 */
public interface OrdinaryIndexMaintainer {

    /**
     * Выполняет один полный maintenance cycle: обеспечить текущее/будущее покрытие, reconcile чтения и безопасно
     * удалить expired ordinary buckets/partitions.
     *
     * @return {@code true}, если цикл начат этим экземпляром; {@code false}, если активный координирующий lock/lease
     *     принадлежит другому экземпляру
     */
    boolean runOnce();

    /**
     * Немедленно обеспечивает только допустимые current/future buckets без пересоздания expired диапазона. Listener
     * вызывает метод после missing-partition/bucket ошибки и затем передаёт пакет обычному Kafka retry.
     *
     * @return {@code true}, если ensure выполнен этим экземпляром; {@code false}, если его выполняет другой владелец
     */
    boolean ensureNow();
}
