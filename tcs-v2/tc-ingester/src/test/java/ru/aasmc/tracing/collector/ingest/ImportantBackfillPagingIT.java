package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.ingest.important.ImportantBackfill;
import ru.aasmc.tracing.collector.ingest.important.ImportantTraceMaintenance;
import ru.aasmc.tracing.collector.persistence.ImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.RuntimeSettingsRevisionRepository;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Постраничный backfill с изменением правила посреди прохода: курсор привязан к версии правила, поэтому
 * новая версия сканирует живое окно с начала и не пропускает трейсы с меньшими trace ID, уже пройденными
 * курсором старой версии. Размер страницы — одна запись, чтобы каждая страница была отдельным циклом.
 */
@IngesterIT
@TestPropertySource(
        properties = {
            "tcs.ingest.topic=otlp-traces-a3p",
            "spring.kafka.consumer.group-id=tc-ingester-a3p",
            "tcs.important.backfill-batch-size=1"
        })
class ImportantBackfillPagingIT {

    private static final String TOPIC = "otlp-traces-a3p";
    private static final String LOW_TRACE = "a3b00000000000000000000000000010";
    private static final String HIGH_TRACE = "a3b00000000000000000000000000020";

    static {
        MessagingITSupport.createTopic(TOPIC);
    }

    private final JdbcProbe probe = JdbcProbe.superuser();
    private final ImportantRuleRepository rules;
    private final RuntimeSettingsRevisionRepository revision;
    private final ImportantBackfill backfill;
    private final ImportantTraceMaintenance maintenance;
    private final MutableClock clock;

    ImportantBackfillPagingIT(
            ImportantRuleRepository rules,
            RuntimeSettingsRevisionRepository revision,
            ImportantBackfill backfill,
            ImportantTraceMaintenance maintenance,
            MutableClock clock) {
        this.rules = rules;
        this.revision = revision;
        this.backfill = backfill;
        this.maintenance = maintenance;
        this.clock = clock;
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
    @DisplayName("смена критериев посреди прохода: новая версия находит трейс за старым курсором")
    void given_criteriaChangedBetweenPages_when_backfillContinues_then_passedTraceNotSkipped() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        // младший трейс совпадает только с будущим критерием, старший — только с первой версией правила
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        LOW_TRACE,
                        "a3b0000000000010",
                        now.minusSeconds(30),
                        now,
                        Map.of("client_id", "a3-page-web"),
                        List.of("client_id")));
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        HIGH_TRACE,
                        "a3b0000000000020",
                        now.minusSeconds(30),
                        now,
                        Map.of("user_id", "a3-page"),
                        List.of("user_id")));
        MessagingITSupport.awaitSpanRow(LOW_TRACE);
        MessagingITSupport.awaitSpanRow(HIGH_TRACE);

        // версия 1 совпадает только со старшим трейсом: первая страница уводит курсор за младший
        ImportantTraceRule rule = ImportantRulesFixture.insertRule(
                rules, revision, "paging", Duration.ofHours(2), new KeyValue("user_id", "a3-page"));
        assertThat(maintenance.runOnce()).isTrue();
        assertThat(importantCount(HIGH_TRACE)).isEqualTo(1);
        assertThat(importantCount(LOW_TRACE)).isZero();

        // версия 2 совпадает только с младшим трейсом — он уже «позади» курсора версии 1
        ImportantRulesFixture.updateRuleCriteria(
                rules, revision, rule, true, Duration.ofHours(2), new KeyValue("client_id", "a3-page-web"));
        for (int cycle = 0; cycle < 10 && backfill.pendingCount() > 0; cycle++) {
            assertThat(maintenance.runOnce()).isTrue();
        }

        assertThat(backfill.pendingCount()).isZero();
        assertThat(importantCount(LOW_TRACE)).isEqualTo(1);
        UUID lowId = DomainIds.traceId(LOW_TRACE).toUuid();
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace_rule_match WHERE trace_id = :id",
                        Map.of("id", lowId)))
                .isEqualTo(1);
    }

    private long importantCount(String traceIdHex) {
        Long count = probe.scalar(
                Long.class,
                "SELECT count(*) FROM tc.important_trace WHERE trace_id = :id",
                Map.of("id", DomainIds.traceId(traceIdHex).toUuid()));
        return count == null ? 0 : count;
    }
}
