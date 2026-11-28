package ru.aasmc.tracing.collector.persistence.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.awaitility.Awaitility.await;
import static ru.aasmc.tracing.collector.persistence.config.ConfigTestSupport.INSTALLED_TIERS;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ru.aasmc.tracing.collector.domain.config.RetentionTiers;
import ru.aasmc.tracing.collector.persistence.PersistenceIT;
import ru.aasmc.tracing.testinfra.JdbcProbe;

@PersistenceIT
class ConfigChangesIT {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final JdbcProbe db = JdbcProbe.superuser();

    @Autowired
    ConfigChanges configChanges;

    @Autowired
    ConfigRevisionRepository revisions;

    @Autowired
    RetentionTiersRepository retentionTiers;

    @AfterEach
    void restoreInstalledTiers() {
        configChanges.apply(_ -> {
            retentionTiers.update(INSTALLED_TIERS);
            return null;
        });
    }

    @Test
    @DisplayName("""
            Given a change of the retention tiers,
            when it is applied,
            then it is committed with the next revision, which the change receives and which is now current""")
    void given_change_when_applied_then_committedWithNextRevision() {
        long before = revisions.current();
        RetentionTiers changed = new RetentionTiers(3, 30);

        long revisionOfChange = configChanges.apply(revision -> {
            retentionTiers.update(changed);
            return revision;
        });

        assertThat(revisionOfChange).isEqualTo(before + 1);
        assertThat(revisions.current()).isEqualTo(before + 1);
        assertThat(retentionTiers.current()).isEqualTo(changed);
    }

    @Test
    @DisplayName("""
            Given a change that fails after it has changed the retention tiers,
            when it is applied,
            then the failure is thrown and neither the tiers nor the revision have changed""")
    void given_failingChange_when_applied_then_rolledBack() {
        long before = revisions.current();

        assertThatIllegalStateException()
                .isThrownBy(() -> configChanges.apply(_ -> {
                    retentionTiers.update(new RetentionTiers(3, 30));
                    throw new IllegalStateException("validation failed");
                }));

        assertThat(revisions.current()).isEqualTo(before);
        assertThat(retentionTiers.current()).isEqualTo(INSTALLED_TIERS);
    }

    @Test
    @DisplayName("""
            Given a change that has changed the retention tiers and has not committed yet,
            when a second change starts,
            then the second one waits before its first read and, once the first has committed,
            reads the tiers the first one wrote, so that its checks see every earlier change""")
    void given_uncommittedChange_when_secondStarts_then_waitsAndSeesFirstChange() {
        RetentionTiers firstChange = new RetentionTiers(3, 30);
        CountDownLatch firstChanged = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CompletableFuture<Long> first = CompletableFuture.supplyAsync(() -> configChanges.apply(revision -> {
            retentionTiers.update(firstChange);
            firstChanged.countDown();
            awaitOpen(releaseFirst);
            return revision;
        }));
        awaitOpen(firstChanged);

        CompletableFuture<RetentionTiers> second =
                CompletableFuture.supplyAsync(() -> configChanges.apply(_ -> retentionTiers.current()));
        await().atMost(TIMEOUT).until(() -> sessionsWaitingForLock() == 1);
        releaseFirst.countDown();

        assertThat(first.orTimeout(TIMEOUT.toSeconds(), TimeUnit.SECONDS).join())
                .isPositive();
        assertThat(second.orTimeout(TIMEOUT.toSeconds(), TimeUnit.SECONDS).join())
                .isEqualTo(firstChange);
    }

    @Test
    @DisplayName("""
            Given a nested change, when it is applied inside another change, then it is refused,
            because the revision would be incremented twice for what is one change""")
    void given_changeInsideChange_when_applied_then_refused() {
        assertThatIllegalStateException()
                .isThrownBy(() -> configChanges.apply(_ -> configChanges.apply(revision -> revision)));
    }

    private int sessionsWaitingForLock() {
        return db.scalar(
                Integer.class,
                "SELECT count(*)::int FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query LIKE '%config_revision%'");
    }

    /** Waits until {@code latch} opens; fails instead of hanging when it does not open within {@link #TIMEOUT}. */
    private static void awaitOpen(CountDownLatch latch) {
        try {
            if (!latch.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                throw new AssertionError("not opened within " + TIMEOUT);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
