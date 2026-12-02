package ru.aasmc.tracing.collector.ingest.write;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Память о недавно записанных ресурсах: ресурс upsert'ится не чаще, чем раз в интервал обновления, а не в каждом
 * пакете.
 *
 * <p>Кеш сравнивает времена приёма записей, а не настенные часы: ресурс записывается заново, когда наибольшее
 * время приёма его спанов в пакете ушло вперёд от запомненного больше чем на интервал. Так догоняющий консьюмер
 * всё равно обновляет {@code last_seen_at} по мере роста времени записей, на что опирается очистка ресурсов.
 *
 * <p>Запоминание привязано к коммиту транзакции базы: {@link #recordOnCommit} регистрирует синхронизацию
 * транзакции, и при откате пакета кеш не меняется — откатившийся пакет никогда не оставляет в кеше хеш без
 * строки в базе. При каждом коммите записи старше окна хранения вытесняются: их ресурсы уже удалены очисткой,
 * поэтому кеш не растёт бесконечно.
 */
public final class ResourceWriteCache {

    private final Duration refreshInterval;
    private final Duration retentionWindow;
    private final Clock clock;
    private final Map<Long, Instant> written = new ConcurrentHashMap<>();

    public ResourceWriteCache(Duration refreshInterval, Duration retentionWindow, Clock clock) {
        this.refreshInterval = refreshInterval;
        this.retentionWindow = retentionWindow;
        this.clock = clock;
    }

    /** Число запомненных ресурсов; для тестов и метрик. */
    public int size() {
        return written.size();
    }

    /**
     * Нужно ли включать ресурс в upsert пакета.
     *
     * @param hash хеш ресурса
     * @param newestReceivedAt наибольшее время приёма среди спанов этого ресурса в пакете
     * @return {@code true}, если кеш не знает хеш или с записанного значения прошло больше интервала обновления
     *     по времени приёма; запись со старым временем никогда не делает ресурс устаревшим
     */
    public boolean isStale(long hash, Instant newestReceivedAt) {
        Instant seenAt = written.get(hash);
        return seenAt == null || newestReceivedAt.isAfter(seenAt.plus(refreshInterval));
    }

    /**
     * Запоминает записанные ресурсы после коммита текущей транзакции; при её откате кеш не меняется. Повторное
     * значение для того же хеша не двигает время назад.
     *
     * @param written записанные хеши с их временем {@code last_seen_at}
     * @throws IllegalStateException вне активной транзакции: без неё не к чему привязать запоминание
     */
    public void recordOnCommit(Map<Long, Instant> written) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException(
                    "recordOnCommit must run inside a transaction: the entries are recorded only after its commit");
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                written.forEach((hash, seenAt) -> ResourceWriteCache.this.written.merge(
                        hash, seenAt, (existing, incoming) -> incoming.isAfter(existing) ? incoming : existing));
                evictExpired();
            }
        });
    }

    /**
     * Вытесняет записи старше окна хранения: их ресурсы уже удалены очисткой, и любая допустимая запись несёт
     * более новое время приёма, поэтому {@link #isStale} для них истинно независимо от записи. Проходит при
     * каждом коммите — карта мала (различные ресурсы окна), и проход дешевле отдельного расписания.
     */
    private void evictExpired() {
        Instant evictBefore = clock.instant().minus(retentionWindow);
        written.entrySet().removeIf(entry -> entry.getValue().isBefore(evictBefore));
    }
}
