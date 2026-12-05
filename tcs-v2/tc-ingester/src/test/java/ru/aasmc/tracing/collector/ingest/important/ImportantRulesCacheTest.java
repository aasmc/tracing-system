package ru.aasmc.tracing.collector.ingest.important;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRetention;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.persistence.ImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.RuntimeSettingsRevisionRepository;

/**
 * Перезагрузка кэша правил по ревизии: снимок меняется только со сменой ревизии, отключённые правила в него
 * не попадают, а сбой чтения пробрасывается, а не превращается в молчаливый пустой снимок. Репозитории —
 * ручные реализации, чтобы считать обращения и управлять сбоями.
 */
class ImportantRulesCacheTest {

    private static final Instant T0 = Instant.parse("2026-12-05T10:00:00Z");

    private final FakeRevision revision = new FakeRevision();
    private final FakeRules rules = new FakeRules();
    private final ImportantRulesCache cache = new ImportantRulesCache(rules, revision);

    ImportantRulesCacheTest() {
        rules.revision = revision;
    }

    @Test
    @DisplayName("в снимок попадают только включённые правила")
    void given_disabledRule_when_snapshot_then_onlyEnabled() {
        rules.rules.add(rule("on", true));
        rules.rules.add(rule("off", false));

        ImportantRulesSnapshot snapshot = cache.snapshot();

        assertThat(snapshot.rules()).extracting(ImportantTraceRule::name).containsExactly("on");
        assertThat(snapshot.revision()).isZero();
    }

    @Test
    @DisplayName("без смены ревизии правила не перечитываются")
    void given_sameRevision_when_snapshotTwice_then_singleLoad() {
        rules.rules.add(rule("on", true));

        cache.snapshot();
        cache.snapshot();

        assertThat(rules.loads).isEqualTo(1);
    }

    @Test
    @DisplayName("смена ревизии перезагружает правила целиком")
    void given_revisionAdvanced_when_snapshot_then_reloaded() {
        rules.rules.add(rule("on", true));
        ImportantRulesSnapshot first = cache.snapshot();

        rules.rules.add(rule("second", true));
        revision.value = 7;
        ImportantRulesSnapshot second = cache.snapshot();

        assertThat(second.revision()).isEqualTo(7);
        assertThat(second.rules()).hasSize(2);
        assertThat(first.rules()).hasSize(1);
        assertThat(rules.loads).isEqualTo(2);
    }

    @Test
    @DisplayName("сбой чтения правил пробрасывается, а не даёт пустой снимок")
    void given_loadFails_when_snapshot_then_exceptionPropagates() {
        rules.failure = new IllegalStateException("database is down");

        assertThatThrownBy(cache::snapshot)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("database is down");

        // после восстановления базы снимок загружается обычным путём
        rules.failure = null;
        assertThat(cache.snapshot().rules()).isEmpty();
    }

    @Test
    @DisplayName("смена ревизии посреди загрузки обнаруживается, и снимок перечитывается")
    void given_revisionChangesDuringLoad_when_snapshot_then_reloaded() {
        rules.rules.add(rule("on", true));
        rules.bumpOnLoad = true;

        ImportantRulesSnapshot snapshot = cache.snapshot();

        assertThat(snapshot.revision()).isEqualTo(1);
        assertThat(snapshot.rules()).hasSize(1);
        assertThat(rules.loads).isEqualTo(2);
    }

    @Test
    @DisplayName("нестабилизирующаяся ревизия — сбой загрузки, а не несогласованный снимок")
    void given_revisionNeverStabilizes_when_snapshot_then_fails() {
        rules.rules.add(rule("on", true));
        rules.alwaysBump = true;

        assertThatThrownBy(cache::snapshot)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("keep changing");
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
                List.of(new KeyValue("user_id", "u-1")));
    }

    /** Ручная реализация ревизии с управляемым значением. */
    private static final class FakeRevision implements RuntimeSettingsRevisionRepository {
        private long value;

        @Override
        public long increment() {
            return ++value;
        }

        @Override
        public long current() {
            return value;
        }
    }

    /** Ручная реализация хранилища правил со счётчиком загрузок, управляемым сбоем и сменой ревизии посреди чтения. */
    private static final class FakeRules implements ImportantRuleRepository {
        private final List<ImportantTraceRule> rules = new ArrayList<>();
        private FakeRevision revision;
        private int loads;
        private RuntimeException failure;
        private boolean bumpOnLoad;
        private boolean alwaysBump;

        @Override
        public List<ImportantTraceRule> findAll() {
            loads++;
            if (failure != null) {
                throw failure;
            }
            if (alwaysBump || bumpOnLoad) {
                // конкурентная мутация коммитится между чтениями родителя и критериев
                revision.value++;
                bumpOnLoad = false;
            }
            return List.copyOf(rules);
        }

        @Override
        public Optional<ImportantTraceRule> findById(UUID id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void insert(ImportantTraceRule rule) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean update(ImportantTraceRule rule, long expectedVersion) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean delete(UUID id, long expectedVersion) {
            throw new UnsupportedOperationException();
        }
    }
}
