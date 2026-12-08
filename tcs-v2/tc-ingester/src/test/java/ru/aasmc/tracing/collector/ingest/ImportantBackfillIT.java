package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.ingest.important.ImportantBackfill;
import ru.aasmc.tracing.collector.ingest.important.ImportantTraceMaintenance;
import ru.aasmc.tracing.collector.persistence.ImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.RuntimeSettingsRevisionRepository;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Догоняющее копирование живых обычных трейсов под новые и изменённые правила: тот же путь копирования, что и
 * у приёма, срок — от первого времени приёма трейса. Проход идемпотентен, а изменение настройки правила не
 * двигает сроки уже существующих совпадений задним числом.
 */
@IngesterIT
@ExtendWith(IngesterOpenSearchCleanupExtension.class)
@TestPropertySource(properties = {"tcs.ingest.topic=otlp-traces-a3b", "spring.kafka.consumer.group-id=tc-ingester-a3b"})
class ImportantBackfillIT {

    private static final String TOPIC = "otlp-traces-a3b";

    static {
        MessagingITSupport.createTopic(TOPIC);
    }

    private final JdbcProbe probe = JdbcProbe.superuser();
    private final ImportantRuleRepository rules;
    private final RuntimeSettingsRevisionRepository revision;
    private final ImportantBackfill backfill;
    private final ImportantTraceMaintenance maintenance;
    private final MutableClock clock;
    private final MeterRegistry registry;
    private final PlatformTransactionManager transactionManager;
    private final ImportantOpenSearchProbe important;
    private final ImportantTraceWriter importantWriter;

    ImportantBackfillIT(
            ImportantRuleRepository rules,
            RuntimeSettingsRevisionRepository revision,
            ImportantBackfill backfill,
            ImportantTraceMaintenance maintenance,
            MutableClock clock,
            MeterRegistry registry,
            PlatformTransactionManager transactionManager,
            OpenSearchClient openSearch,
            ImportantTraceWriter importantWriter) {
        this.rules = rules;
        this.revision = revision;
        this.backfill = backfill;
        this.maintenance = maintenance;
        this.clock = clock;
        this.registry = registry;
        this.transactionManager = transactionManager;
        important = new ImportantOpenSearchProbe(openSearch);
        this.importantWriter = importantWriter;
    }

    @BeforeEach
    void realClockAndIngesterRole() {
        clock.reset();
        TestRoles.asIngester();
    }

    @AfterEach
    void clearRole() {
        TestRoles.clear();
    }

    @Test
    @DisplayName("новое правило догоняет живые трейсы: срок считается от первого приёма, а не от backfill")
    void given_liveTracesAndNewRule_when_backfillRuns_then_copiedFromFirstReceipt() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant firstAt = now.minus(Duration.ofMinutes(10));
        Instant secondAt = now.minus(Duration.ofMinutes(5));
        RecordMetadata first = MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a3b00000000000000000000000000001",
                        "a3b0000000000001",
                        firstAt.minusSeconds(30),
                        firstAt,
                        Map.of("user_id", "a3b-user"),
                        List.of("user_id")));
        RecordMetadata second = MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a3b00000000000000000000000000002",
                        "a3b0000000000002",
                        secondAt.minusSeconds(30),
                        secondAt,
                        Map.of("user_id", "a3b-user"),
                        List.of("user_id")));
        MessagingITSupport.awaitCommittedOffsets("tc-ingester-a3b", TOPIC, List.of(first, second));
        MessagingITSupport.awaitSpanRow("a3b00000000000000000000000000001");
        MessagingITSupport.awaitSpanRow("a3b00000000000000000000000000002");
        // до создания правила трейсы не важны
        assertThat(importantCount("a3b00000000000000000000000000001")).isZero();
        assertThat(importantCount("a3b00000000000000000000000000002")).isZero();

        ImportantRulesFixture.insertRule(
                rules, revision, "backfill-users", Duration.ofHours(2), new KeyValue("user_id", "a3b-user"));
        double backfilledBefore = counter("tcs.important.backfill.traces");
        assertThat(important.count(
                        "attribute",
                        DomainIds.traceId("a3b00000000000000000000000000001").toUuid()))
                .isEqualTo(1);
        assertThat(important.count(
                        "attribute",
                        DomainIds.traceId("a3b00000000000000000000000000002").toUuid()))
                .isEqualTo(1);
        assertThat(importantWriter.findMatchingTraceIds(
                        List.of(new KeyValue("user_id", "a3b-user"), new KeyValue("user_id", "a3b-user")),
                        new UUID(0, 0),
                        10))
                .hasSize(2);
        runMaintenanceUntilIdle();

        UUID firstId = DomainIds.traceId("a3b00000000000000000000000000001").toUuid();
        UUID secondId = DomainIds.traceId("a3b00000000000000000000000000002").toUuid();
        assertThat(important.expiresAt(firstId))
                .isEqualTo(important.firstReceivedAt(firstId).plus(Duration.ofHours(2)));
        assertThat(important.expiresAt(secondId))
                .isEqualTo(important.firstReceivedAt(secondId).plus(Duration.ofHours(2)));
        assertThat(important.matchCount(firstId)).isEqualTo(1);
        assertThat(important.count("important-span", firstId)).isEqualTo(1);
        assertThat(backfill.pendingCount()).isZero();
        // счётчик мог вырасти и на трейсы других тестовых классов общей базы — важно, что не меньше своих
        assertThat(counter("tcs.important.backfill.traces")).isGreaterThanOrEqualTo(backfilledBefore + 2);
    }

    @Test
    @DisplayName("повторный проход backfill не создаёт дублей и не двигает счётчики")
    void given_secondRun_when_nothingNew_then_idempotent() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        RecordMetadata metadata = MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a3b00000000000000000000000000003",
                        "a3b0000000000003",
                        now.minusSeconds(30),
                        now,
                        Map.of("user_id", "a3b-idem"),
                        List.of("user_id")));
        MessagingITSupport.awaitCommittedOffsets("tc-ingester-a3b", TOPIC, List.of(metadata));
        MessagingITSupport.awaitSpanRow("a3b00000000000000000000000000003");
        ImportantRulesFixture.insertRule(
                rules, revision, "backfill-idem", Duration.ofHours(2), new KeyValue("user_id", "a3b-idem"));
        runMaintenanceUntilIdle();
        double backfilledAfterFirst = counter("tcs.important.backfill.traces");

        runMaintenanceUntilIdle();

        UUID traceId = DomainIds.traceId("a3b00000000000000000000000000003").toUuid();
        assertThat(important.count("important-span", traceId)).isEqualTo(1);
        assertThat(counter("tcs.important.backfill.traces")).isEqualTo(backfilledAfterFirst);
    }

    @Test
    @DisplayName("изменение срока правила не двигает сроки уже существующих совпадений задним числом")
    void given_ruleRetentionChanged_when_backfillRuns_then_existingExpiryUntouched() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a3b00000000000000000000000000004",
                        "a3b0000000000004",
                        now.minusSeconds(30),
                        now,
                        Map.of("user_id", "a3b-retention"),
                        List.of("user_id")));
        MessagingITSupport.awaitSpanRow("a3b00000000000000000000000000004");
        ImportantTraceRule rule = ImportantRulesFixture.insertRule(
                rules, revision, "backfill-retention", Duration.ofHours(2), new KeyValue("user_id", "a3b-retention"));
        runMaintenanceUntilIdle();
        UUID traceId = DomainIds.traceId("a3b00000000000000000000000000004").toUuid();
        Instant expiryBefore = important.expiresAt(traceId);
        assertThat(expiryBefore).isEqualTo(important.firstReceivedAt(traceId).plus(Duration.ofHours(2)));

        ImportantRulesFixture.updateRule(rules, revision, rule, true, Duration.ofHours(3));
        runMaintenanceUntilIdle();

        // повторная обработка того же совпадения срок не продлевает
        assertThat(important.expiresAt(traceId)).isEqualTo(expiryBefore);
        assertThat(important.matchCount(traceId)).isEqualTo(1);
    }

    @Test
    @DisplayName("отключённое правило не догоняет трейсы")
    void given_disabledRule_when_backfillRuns_then_notCopied() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a3b00000000000000000000000000005",
                        "a3b0000000000005",
                        now.minusSeconds(30),
                        now,
                        Map.of("user_id", "a3b-disabled"),
                        List.of("user_id")));
        MessagingITSupport.awaitSpanRow("a3b00000000000000000000000000005");
        ImportantRulesFixture.insertDisabledRule(
                rules, revision, "backfill-disabled", Duration.ofHours(2), new KeyValue("user_id", "a3b-disabled"));

        runMaintenanceUntilIdle();

        assertThat(importantCount("a3b00000000000000000000000000005")).isZero();
    }

    @Test
    @DisplayName("rollback JDBC не откатывает copies и не публикует cursor: повтор идемпотентен")
    void given_rolledBackChunk_when_rerun_then_samePageReprocessed() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a3b00000000000000000000000000006",
                        "a3b0000000000006",
                        now.minusSeconds(30),
                        now,
                        Map.of("user_id", "a3b-rollback"),
                        List.of("user_id")));
        MessagingITSupport.awaitSpanRow("a3b00000000000000000000000000006");
        ImportantRulesFixture.insertRule(
                rules, revision, "backfill-rollback", Duration.ofHours(2), new KeyValue("user_id", "a3b-rollback"));
        double backfilledBefore = counter("tcs.important.backfill.traces");

        // страница обрабатывается внутри транзакции, но транзакция откатывается
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            backfill.runChunk(now);
            status.setRollbackOnly();
        });

        // OpenSearch не откатывается с JDBC, но завершённость правила и метрика не публикуются
        assertThat(importantCount("a3b00000000000000000000000000006")).isEqualTo(1);
        assertThat(counter("tcs.important.backfill.traces")).isEqualTo(backfilledBefore);

        // повтор обрабатывает ту же страницу без дублей и публикует завершённость/метрику
        runMaintenanceUntilIdle();
        assertThat(importantCount("a3b00000000000000000000000000006")).isEqualTo(1);
        UUID traceId = DomainIds.traceId("a3b00000000000000000000000000006").toUuid();
        assertThat(important.count("important-span", traceId)).isEqualTo(1);
        assertThat(counter("tcs.important.backfill.traces")).isGreaterThanOrEqualTo(backfilledBefore + 1);
    }

    /** Гоняет циклы обслуживания, пока все отстающие правила не догонят (страницы ограничены). */
    private void runMaintenanceUntilIdle() {
        for (int cycle = 0; cycle < 20 && (backfill.pendingCount() > 0 || cycle == 0); cycle++) {
            assertThat(maintenance.runOnce()).isTrue();
        }
        assertThat(backfill.pendingCount()).isZero();
    }

    private long importantCount(String traceIdHex) {
        return important.registryCount(DomainIds.traceId(traceIdHex).toUuid());
    }

    private double counter(String name) {
        Counter counter = registry.find(name).counter();
        return counter == null ? 0.0 : counter.count();
    }
}
