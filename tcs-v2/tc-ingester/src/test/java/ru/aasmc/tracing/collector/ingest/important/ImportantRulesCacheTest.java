package ru.aasmc.tracing.collector.ingest.important;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRetention;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.opensearch.settings.ImportantRulesSnapshotStrategy;

/** Каждый batch получает новый полный snapshot; revision shortcut и устаревшее кэширование отсутствуют. */
class ImportantRulesCacheTest {

    private static final Instant T0 = Instant.parse("2026-12-05T10:00:00Z");

    private final FakeSnapshots snapshots = new FakeSnapshots();
    private final ImportantRulesCache cache = new ImportantRulesCache(snapshots);

    @Test
    @DisplayName("в снимок попадают только включённые правила с исходным порядком критериев")
    void given_disabledRule_when_snapshot_then_onlyEnabled() {
        snapshots.rules.add(rule("on", true));
        snapshots.rules.add(rule("off", false));

        ImportantRulesSnapshot snapshot = cache.snapshot();

        assertThat(snapshot.rules()).extracting(ImportantTraceRule::name).containsExactly("on");
        assertThat(snapshot.rules().getFirst().criteria())
                .containsExactly(new KeyValue("user_id", "u-1"), new KeyValue("env", "prod"));
    }

    @Test
    @DisplayName("каждый вызов перечитывает полный список и видит mutation без revision")
    void given_changedRules_when_snapshotTwice_then_freshSnapshotEachTime() {
        snapshots.rules.add(rule("on", true));
        ImportantRulesSnapshot first = cache.snapshot();
        snapshots.rules.add(rule("second", true));

        ImportantRulesSnapshot second = cache.snapshot();

        assertThat(first.rules()).hasSize(1);
        assertThat(second.rules()).hasSize(2);
        assertThat(second).isNotSameAs(first);
        assertThat(snapshots.loads).isEqualTo(2);
    }

    @Test
    @DisplayName("сбой чтения правил пробрасывается, а не даёт пустой или прежний снимок")
    void given_loadFails_when_snapshot_then_exceptionPropagates() {
        snapshots.rules.add(rule("on", true));
        assertThat(cache.snapshot().rules()).hasSize(1);
        snapshots.failure = new IllegalStateException("OpenSearch is down");

        assertThatThrownBy(cache::snapshot)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("OpenSearch is down");

        snapshots.failure = null;
        snapshots.rules.clear();
        assertThat(cache.snapshot().rules()).isEmpty();
        assertThat(snapshots.loads).isEqualTo(3);
    }

    private static ImportantTraceRule rule(String name, boolean enabled) {
        return new ImportantTraceRule(
                UUID.randomUUID(),
                name,
                new ImportantTraceRetention(Duration.ofHours(1)),
                enabled,
                1L,
                T0,
                T0,
                List.of(new KeyValue("user_id", "u-1"), new KeyValue("env", "prod")));
    }

    /** Ручная стратегия считает полные загрузки и управляет сбоем без revision repository. */
    private static final class FakeSnapshots implements ImportantRulesSnapshotStrategy {
        private final List<ImportantTraceRule> rules = new ArrayList<>();
        private int loads;
        private RuntimeException failure;

        @Override
        public List<ImportantTraceRule> loadSnapshot() {
            loads++;
            if (failure != null) {
                throw failure;
            }
            return List.copyOf(rules);
        }
    }
}
