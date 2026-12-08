package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.aasmc.tracing.collector.ingest.write.ResourceWriteCache;
import ru.aasmc.tracing.testinfra.MutableClock;

/**
 * Bucket-aware кеш записанных ресурсов: freshness проверяется по bucket/resourceHash и времени записей,
 * а запоминание привязано к коммиту транзакции.
 */
@IngesterIT
class ResourceWriteCacheIT {

    private static final Instant T0 = Instant.parse("2042-01-01T00:00:00Z");
    private static final Duration REFRESH = Duration.ofMinutes(10);

    private final ResourceWriteCache cache;
    private final TransactionTemplate tx;

    ResourceWriteCacheIT(ResourceWriteCache cache, PlatformTransactionManager transactionManager) {
        this.cache = cache;
        this.tx = new TransactionTemplate(transactionManager);
    }

    @Test
    @DisplayName("обновление решается временем записей: свежо внутри интервала, устарело после, старшие не устаревают")
    void given_committedEntry_when_isStale_then_decidedByRecordTime() {
        long hash = 4_200_000_001L;
        assertThat(cache.isStale(hash, T0)).isTrue();

        tx.executeWithoutResult(status -> cache.recordOnCommit(Map.of(hash, T0.plus(Duration.ofMinutes(5)))));

        assertThat(cache.isStale(hash, T0.plus(Duration.ofMinutes(5)))).isFalse();
        assertThat(cache.isStale(hash, T0)).isFalse();
        assertThat(cache.isStale(hash, T0.plus(Duration.ofMinutes(15)).plusSeconds(1)))
                .isTrue();

        // повторные записи двигают время только вперёд
        tx.executeWithoutResult(status -> cache.recordOnCommit(Map.of(hash, T0.minus(REFRESH))));
        assertThat(cache.isStale(hash, T0.plus(Duration.ofMinutes(15)).plusSeconds(1)))
                .isTrue();
        tx.executeWithoutResult(status -> cache.recordOnCommit(Map.of(hash, T0.plus(REFRESH))));
        assertThat(cache.isStale(hash, T0.plus(Duration.ofMinutes(15)).plusSeconds(1)))
                .isFalse();
    }

    @Test
    @DisplayName("свежесть в одном bucket не подавляет новый bucket того же ресурса, повтор остаётся свежим")
    void given_cachedResourceInFirstBucket_when_secondBucketChecked_then_itIsStaleOnce() {
        long hash = 4_200_000_020L;
        Instant secondBucket = T0.plus(Duration.ofMinutes(10));
        ResourceWriteCache local = new ResourceWriteCache(REFRESH, Duration.ofMinutes(30), new MutableClock(T0));
        tx.executeWithoutResult(status -> local.recordOnCommit(List.of(local.at(hash, T0))));

        assertThat(local.isStale(hash, T0)).isFalse();
        assertThat(local.isStale(hash, secondBucket)).isTrue();

        tx.executeWithoutResult(status -> local.recordOnCommit(List.of(local.at(hash, secondBucket))));
        tx.executeWithoutResult(
                status -> local.recordOnCommit(List.of(local.at(hash, T0), local.at(hash, secondBucket))));

        assertThat(local.size()).isEqualTo(2);
        assertThat(local.isStale(hash, T0)).isFalse();
        assertThat(local.isStale(hash, secondBucket)).isFalse();
    }

    @Test
    @DisplayName("откатившаяся транзакция не оставляет записи в кеше, и ресурс записывается снова")
    void given_rolledBackTransaction_when_isStale_then_entryAbsent() {
        long hash = 4_200_000_002L;

        tx.execute(status -> {
            cache.recordOnCommit(Map.of(hash, T0));
            status.setRollbackOnly();
            return null;
        });

        assertThat(cache.isStale(hash, T0.plus(Duration.ofMinutes(1)))).isTrue();
    }

    @Test
    @DisplayName("записи старше окна хранения вытесняются при коммите, а свежая запись выживает")
    void given_entryOlderThanWindow_when_nextCommit_then_evictedAndFreshSurvives() {
        MutableClock cacheClock = new MutableClock(T0);
        ResourceWriteCache local = new ResourceWriteCache(REFRESH, Duration.ofMinutes(30), cacheClock);
        tx.executeWithoutResult(status -> local.recordOnCommit(Map.of(4_200_000_010L, T0)));
        assertThat(local.size()).isEqualTo(1);

        cacheClock.advance(Duration.ofHours(1));
        tx.executeWithoutResult(status -> local.recordOnCommit(Map.of(4_200_000_011L, cacheClock.instant())));

        assertThat(local.size()).isEqualTo(1);
        assertThat(local.isStale(4_200_000_010L, cacheClock.instant())).isTrue();
        assertThat(local.isStale(4_200_000_011L, cacheClock.instant())).isFalse();
    }

    @Test
    @DisplayName("запоминание вне транзакции падает сразу: нет коммита, к которому привязать запись")
    void given_noTransaction_when_recordOnCommit_then_illegalState() {
        assertThatThrownBy(() -> cache.recordOnCommit(Map.of(4_200_000_003L, T0)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("transaction");
    }
}
