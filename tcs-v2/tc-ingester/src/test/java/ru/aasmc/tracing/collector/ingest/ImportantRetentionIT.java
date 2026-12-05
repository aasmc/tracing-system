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
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.ingest.important.ImportantTraceMaintenance;
import ru.aasmc.tracing.collector.ingest.partition.PartitionMaintainer;
import ru.aasmc.tracing.collector.persistence.ImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.RuntimeSettingsRevisionRepository;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Retention важных трейсов на управляемых часах: обычные строки и ресурс исчезают с часовым хранилищем,
 * важная копия остаётся и удаляется ровно после своего {@code expires_at} вместе со спанами, атрибутами,
 * совпадениями и осиротевшим ресурсом; свежие важные трейсы очистка не трогает. Шкала — реальное «сейчас»:
 * брокер отклоняет метки дальше нескольких минут в будущем, а общие партиции и ресурсы после drop
 * пересоздаются каждым тестом заново.
 */
@IngesterIT
@TestPropertySource(properties = {"tcs.ingest.topic=otlp-traces-a3c", "spring.kafka.consumer.group-id=tc-ingester-a3c"})
class ImportantRetentionIT {

    private static final String TOPIC = "otlp-traces-a3c";
    private static final String GROUP = "tc-ingester-a3c";
    private static final String EXPIRING_TRACE = "a3c00000000000000000000000000001";
    private static final String FRESH_TRACE = "a3c00000000000000000000000000002";

    static {
        MessagingITSupport.createTopic(TOPIC);
    }

    private final JdbcProbe probe = JdbcProbe.superuser();
    private final ImportantRuleRepository rules;
    private final RuntimeSettingsRevisionRepository revision;
    private final PartitionMaintainer partitionMaintainer;
    private final ImportantTraceMaintenance importantMaintenance;
    private final MutableClock clock;
    private final MeterRegistry registry;

    ImportantRetentionIT(
            ImportantRuleRepository rules,
            RuntimeSettingsRevisionRepository revision,
            PartitionMaintainer partitionMaintainer,
            ImportantTraceMaintenance importantMaintenance,
            MutableClock clock,
            MeterRegistry registry) {
        this.rules = rules;
        this.revision = revision;
        this.partitionMaintainer = partitionMaintainer;
        this.importantMaintenance = importantMaintenance;
        this.clock = clock;
        this.registry = registry;
    }

    @BeforeEach
    void ingesterRole() {
        TestRoles.asIngester();
    }

    @AfterEach
    void clearRoleAndClock() {
        TestRoles.clear();
        clock.reset();
    }

    @Test
    @DisplayName("важный трейс переживает обычный часовой drop и удаляется ровно после своего срока")
    void given_importantTrace_when_ordinaryRetentionPasses_then_survivesUntilOwnExpiry() {
        Instant t0 = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        clock.setInstant(t0);
        ImportantRulesFixture.insertRule(
                rules, revision, "a3c-expire", Duration.ofHours(2), new KeyValue("user_id", "a3c-expire"));
        ImportantRulesFixture.insertRule(
                rules, revision, "a3c-fresh", Duration.ofHours(24), new KeyValue("user_id", "a3c-fresh"));
        RecordMetadata expiring = MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        EXPIRING_TRACE,
                        "a3c0000000000001",
                        t0.minusSeconds(30),
                        t0,
                        Map.of("user_id", "a3c-expire"),
                        List.of("user_id"),
                        "expire-service"));
        RecordMetadata fresh = MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        FRESH_TRACE,
                        "a3c0000000000002",
                        t0.minusSeconds(30),
                        t0,
                        Map.of("user_id", "a3c-fresh"),
                        List.of("user_id"),
                        "fresh-service"));
        UUID expiringId = awaitImportantTrace(EXPIRING_TRACE);
        UUID freshId = awaitImportantTrace(FRESH_TRACE);
        MessagingITSupport.awaitCommittedOffsets(GROUP, TOPIC, List.of(expiring, fresh));
        long expiringResource = resourceHashOf(expiringId);
        long freshResource = resourceHashOf(freshId);
        assertThat(importantResourceCount(expiringResource)).isEqualTo(1);
        assertThat(importantResourceCount(freshResource)).isEqualTo(1);

        // обычное хранилище стареет: партиции и ресурс удаляются, важная копия остаётся
        clock.setInstant(t0.plus(Duration.ofMinutes(90)));
        assertThat(partitionMaintainer.runOnce()).isTrue();
        assertThat(probe.spanCount(DomainIds.traceId(EXPIRING_TRACE).toUuid())).isZero();
        assertThat(probe.resource(expiringResource)).isNull();
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_span WHERE trace_id = :id",
                        Map.of("id", expiringId)))
                .isEqualTo(1);
        assertThat(importantResourceCount(expiringResource)).isEqualTo(1);

        // непосредственно перед сроком трейс ещё жив (чужие истёкшие строки общей базы очистка
        // удаляет законно, поэтому проверяется именно наш трейс, а не счётчик)
        double expiredBefore = counter("tcs.important.expired");
        clock.setInstant(t0.plus(Duration.ofHours(2)).minusSeconds(1));
        assertThat(importantMaintenance.runOnce()).isTrue();
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace WHERE trace_id = :id",
                        Map.of("id", expiringId)))
                .isEqualTo(1);

        // ровно в срок трейс удаляется: условие очистки — expires_at <= now
        clock.setInstant(t0.plus(Duration.ofHours(2)));
        assertThat(importantMaintenance.runOnce()).isTrue();

        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace WHERE trace_id = :id",
                        Map.of("id", expiringId)))
                .isZero();
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_span WHERE trace_id = :id",
                        Map.of("id", expiringId)))
                .isZero();
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace_attribute WHERE trace_id = :id",
                        Map.of("id", expiringId)))
                .isZero();
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace_rule_match WHERE trace_id = :id",
                        Map.of("id", expiringId)))
                .isZero();
        assertThat(importantResourceCount(expiringResource)).isZero();
        // свежий важный трейс со сроком в сутки очистка не тронула
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace WHERE trace_id = :id",
                        Map.of("id", freshId)))
                .isEqualTo(1);
        assertThat(importantResourceCount(freshResource)).isEqualTo(1);
        // счётчик мог вырасти и на истёкших строках других тестов общей базы — важно, что не меньше своей
        assertThat(counter("tcs.important.expired")).isGreaterThanOrEqualTo(expiredBefore + 1);
    }

    private UUID awaitImportantTrace(String traceIdHex) {
        UUID traceId = DomainIds.traceId(traceIdHex).toUuid();
        Awaitility.await()
                .atMost(MessagingITSupport.AWAIT)
                .untilAsserted(() -> assertThat(probe.scalar(
                                Long.class,
                                "SELECT count(*) FROM tc.important_trace WHERE trace_id = :id",
                                Map.of("id", traceId)))
                        .isEqualTo(1));
        return traceId;
    }

    private long resourceHashOf(UUID traceId) {
        Long hash = probe.scalar(
                Long.class, "SELECT resource_hash FROM tc.important_span WHERE trace_id = :id", Map.of("id", traceId));
        if (hash == null) {
            throw new IllegalStateException("important span is missing for " + traceId);
        }
        return hash;
    }

    private long importantResourceCount(long resourceHash) {
        Long count = probe.scalar(
                Long.class,
                "SELECT count(*) FROM tc.important_resource WHERE resource_hash = :hash",
                Map.of("hash", resourceHash));
        return count == null ? 0 : count;
    }

    private double counter(String name) {
        Counter counter = registry.find(name).counter();
        return counter == null ? 0.0 : counter.count();
    }
}
