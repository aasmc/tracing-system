package ru.aasmc.tracing.collector.ingest.write;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Память о ресурсах, записанных в конкретные временные buckets. Ключом является пара {@code (bucket, resourceHash)},
 * поэтому ресурс, свежий в одном bucket, не подавляет обязательную запись того же resourceHash в новом bucket.
 * Повтор в том же bucket остаётся идемпотентным и не требует повторного upsert до истечения refresh interval.
 *
 * <p>Значением является наибольшее receivedAt ресурса в этом bucket, а не глобальное last_seen_at. Это сохраняет
 * ограниченный размер cache: после прекращения записей bucket-записи вытесняются по окну хранения независимо друг
 * от друга. Повтор старого receivedAt не двигает freshness назад.
 *
 * <p>Запоминание привязано к commit оставшейся JDBC-транзакции: {@link #recordOnCommit} регистрирует синхронизацию,
 * и при откате cache не меняется. Поэтому неуспешный пакет не скрывает ресурсы при повторе.
 */
public final class ResourceWriteCache {

    private final Duration refreshInterval;
    private final Duration retentionWindow;
    private final Duration bucketWidth;
    private final Clock clock;
    private final Map<BucketResource, Instant> written = new ConcurrentHashMap<>();

    /**
     * Создаёт cache с десятиминутной сеткой OpenSearch buckets.
     *
     * @param refreshInterval интервал, внутри которого повтор в том же bucket не требует записи
     * @param retentionWindow срок, после которого bucket-записи вытесняются
     * @param clock источник времени вытеснения
     */
    public ResourceWriteCache(Duration refreshInterval, Duration retentionWindow, Clock clock) {
        this(refreshInterval, retentionWindow, Duration.ofMinutes(10), clock);
    }

    /**
     * Создаёт cache с явной временной сеткой. Она должна совпадать с retention bucket writer; для OpenSearch это
     * десять минут. Старый JDBC path может использовать ту же сетку без изменения монотонного upsert.
     *
     * @param refreshInterval интервал freshness внутри одного bucket
     * @param retentionWindow срок хранения bucket-записей
     * @param bucketWidth положительная ширина bucket
     * @param clock источник времени вытеснения
     */
    public ResourceWriteCache(Duration refreshInterval, Duration retentionWindow, Duration bucketWidth, Clock clock) {
        if (refreshInterval.isZero()
                || refreshInterval.isNegative()
                || retentionWindow.isZero()
                || retentionWindow.isNegative()
                || bucketWidth.isZero()
                || bucketWidth.isNegative()) {
            throw new IllegalArgumentException("Resource cache durations must be positive");
        }
        this.refreshInterval = refreshInterval;
        this.retentionWindow = retentionWindow;
        this.bucketWidth = bucketWidth;
        this.clock = clock;
    }

    /** Число различных пар bucket/resourceHash; для тестов и метрик. */
    public int size() {
        return written.size();
    }

    /** Удаляет всю freshness-информацию, например при пересоздании хранилища в управляемом окружении. */
    public void clear() {
        written.clear();
    }

    /**
     * Проверяет freshness только в указанном bucket. Отсутствие пары всегда означает stale, даже если тот же hash
     * свеж в другом bucket. Внутри существующей пары решение зависит от receivedAt и refresh interval.
     *
     * @param hash хеш ресурса
     * @param bucket момент внутри проверяемого bucket
     * @return {@code true}, если ресурс в этом bucket отсутствует или требует обновления
     */
    public boolean isStale(long hash, Instant bucket) {
        Instant seenAt = written.get(key(hash, bucket));
        return seenAt == null || bucket.isAfter(seenAt.plus(refreshInterval));
    }

    /**
     * Совместимый single-bucket вариант для прежних JDBC callers. Метка одновременно задаёт bucket и seenAt;
     * production fan-out использует коллекционный вариант со всеми buckets, а не только последним seenAt.
     *
     * @param singleBucket ресурс и его метка в одном bucket
     */
    public void recordOnCommit(Map<Long, Instant> singleBucket) {
        recordOnCommit(singleBucket.entrySet().stream()
                .map(entry -> at(entry.getKey(), entry.getValue()))
                .toList());
    }

    /**
     * Запоминает все записанные bucket/resource пары после commit. Повторное значение двигает seenAt только вперёд;
     * вытеснение выполняется после каждого commit и не позволяет cache расти за пределы активного окна buckets.
     *
     * @param writes различные bucket/resource записи пакета с их bucket-local seenAt
     * @throws IllegalStateException вне активной транзакции: без неё не к чему привязать запоминание
     */
    public void recordOnCommit(Collection<BucketResourceWrite> writes) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException(
                    "recordOnCommit must run inside a transaction: the entries are recorded only after its commit");
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                writes.forEach(write -> written.merge(
                        key(write.resourceHash(), write.bucket()),
                        write.seenAt(),
                        (existing, incoming) -> incoming.isAfter(existing) ? incoming : existing));
                evictExpired();
            }
        });
    }

    /**
     * Создаёт кандидата для cache из receivedAt по сетке этого экземпляра. Writer применяет ту же сетку, поэтому
     * resource fan-out и freshness используют одинаковые ключи.
     *
     * @param hash хеш ресурса
     * @param receivedAt метка спана ресурса
     * @return запись с bucket-local seenAt
     */
    public BucketResourceWrite at(long hash, Instant receivedAt) {
        BucketResource key = key(hash, receivedAt);
        return new BucketResourceWrite(hash, key.lowerBound(), receivedAt);
    }

    private BucketResource key(long hash, Instant receivedAt) {
        long seconds = receivedAt.getEpochSecond();
        long widthSeconds = bucketWidth.toSeconds();
        Instant lowerBound = Instant.ofEpochSecond(seconds - Math.floorMod(seconds, widthSeconds));
        return new BucketResource(hash, lowerBound);
    }

    private void evictExpired() {
        Instant evictBefore = clock.instant().minus(retentionWindow);
        written.entrySet().removeIf(entry -> entry.getValue().isBefore(evictBefore));
    }

    /** Ключ cache без времени последней записи; сама метка freshness хранится отдельно в map value. */
    private record BucketResource(long hash, Instant lowerBound) {}

    /**
     * Описание ресурса в одном concrete bucket. Метод {@link ResourceWriteCache#at(long, Instant)} вычисляет bucket
     * по receivedAt и использует его как bucket-local seenAt; последующий merge оставляет наибольшее значение среди спанов.
     *
     * @param resourceHash хеш ресурса
     * @param bucket нижняя граница concrete bucket
     * @param seenAt наибольшее receivedAt ресурса в этом bucket
     */
    public record BucketResourceWrite(long resourceHash, Instant bucket, Instant seenAt) {

        /** Проверяет обязательные временные компоненты. */
        public BucketResourceWrite {
            Objects.requireNonNull(bucket, "bucket");
            Objects.requireNonNull(seenAt, "seenAt");
        }
    }
}
