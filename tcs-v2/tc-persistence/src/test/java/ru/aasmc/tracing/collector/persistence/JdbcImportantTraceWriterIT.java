package ru.aasmc.tracing.collector.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanStatus;
import ru.aasmc.tracing.collector.domain.trace.StatusCode;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy.RuleMatch;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter.TraceStats;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Долговременное хранилище важных трейсов на настоящей базе: регистрация, совпадения, копирование из обычных
 * таблиц, кандидаты backfill и пакетная очистка. Обычные строки пишутся боевым {@link SpanBatchWriter}, чтобы
 * копия читала ровно их. У каждого теста свой трейс и свои значения критериев: обычные таблицы общие, а
 * копирование и поиск кандидатов идут по ним целиком. Месяц 2033-05 — свой, чтобы партиции других тестов
 * не пересекались.
 */
@PersistenceIT
class JdbcImportantTraceWriterIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant RECEIVED = Instant.parse("2033-05-01T10:00:00Z");
    private static final Instant NOW = Instant.parse("2033-05-01T10:05:00Z");
    private static final UUID RULE_A = UUID.fromString("33000000-0000-0000-0000-00000000000a");
    private static final UUID RULE_B = UUID.fromString("33000000-0000-0000-0000-00000000000b");

    private final JdbcProbe probe = JdbcProbe.superuser();
    private final ImportantTraceWriter writer;
    private final SpanBatchWriter spanWriter;
    private final PartitionRepository partitions;

    JdbcImportantTraceWriterIT(
            ImportantTraceWriter writer, SpanBatchWriter spanWriter, PartitionRepository partitions) {
        this.writer = writer;
        this.spanWriter = spanWriter;
        this.partitions = partitions;
    }

    @BeforeEach
    void cleanAndUseIngesterRole() {
        probe.update("DELETE FROM tc.important_trace", Map.of());
        probe.update("DELETE FROM tc.important_resource", Map.of());
        TestRoles.asIngester();
    }

    @AfterEach
    void clearRole() {
        TestRoles.clear();
    }

    @Test
    @DisplayName("новый трейс регистрируется с совпадением и копируется со спанами, атрибутами и ресурсом")
    void given_newTrace_when_copyImportant_then_registeredMatchedAndCopied() {
        String trace = "cc330000000000000000000000000001";
        writeOrdinaryBatch(trace, "user_id", "u-copy", RECEIVED, "cc33000000000001");
        ImportantTraceCopy copy =
                copy(trace, RECEIVED, RECEIVED, List.of(match(RULE_A, "vip", RECEIVED.plus(Duration.ofHours(2)))));

        ImportantCopyResult result = writer.copyImportant(List.of(copy), NOW);

        assertThat(result.traces()).isEqualTo(1);
        assertThat(result.spansCopied()).isEqualTo(1);
        UUID traceId = DomainIds.traceId(trace).toUuid();
        assertThat(probe.instant(
                        "SELECT expires_at FROM tc.important_trace WHERE trace_id = :id", Map.of("id", traceId)))
                .isEqualTo(RECEIVED.plus(Duration.ofHours(2)));
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace_rule_match WHERE trace_id = :id AND rule_id = :ruleId",
                        Map.of("id", traceId, "ruleId", RULE_A)))
                .isEqualTo(1);
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_span WHERE trace_id = :id",
                        Map.of("id", traceId)))
                .isEqualTo(1);
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace_attribute WHERE trace_id = :id AND key = 'user_id'",
                        Map.of("id", traceId)))
                .isEqualTo(1);
        assertThat(probe.scalar(Long.class, """
                        SELECT count(*) FROM tc.important_resource r
                        JOIN tc.important_span s ON s.resource_hash = r.resource_hash WHERE s.trace_id = :id
                        """, Map.of("id", traceId))).isEqualTo(1);
    }

    @Test
    @DisplayName("повторное копирование без новых совпадений обновляет поля, но не срок")
    void given_existingTrace_when_copiedWithoutMatches_then_fieldsUpdatedExpiryUntouched() {
        String trace = "cc330000000000000000000000000002";
        writeOrdinaryBatch(trace, "user_id", "u-late", RECEIVED, "cc33000000000001");
        Instant expiry = RECEIVED.plus(Duration.ofHours(2));
        writer.copyImportant(List.of(copy(trace, RECEIVED, RECEIVED, List.of(match(RULE_A, "vip", expiry)))), NOW);
        Instant lateReceived = RECEIVED.plus(Duration.ofMinutes(5));
        writeOrdinaryBatch(trace, "user_id", "u-late", lateReceived, "cc33000000000002");

        writer.copyImportant(List.of(copy(trace, lateReceived, lateReceived, List.of())), NOW.plusSeconds(60));

        UUID traceId = DomainIds.traceId(trace).toUuid();
        assertThat(probe.instant(
                        "SELECT expires_at FROM tc.important_trace WHERE trace_id = :id", Map.of("id", traceId)))
                .isEqualTo(expiry);
        assertThat(probe.instant(
                        "SELECT last_received_at FROM tc.important_trace WHERE trace_id = :id", Map.of("id", traceId)))
                .isEqualTo(lateReceived);
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_span WHERE trace_id = :id",
                        Map.of("id", traceId)))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("новое совпадение с бо́льшим сроком продлевает хранение, повторное — нет")
    void given_existingTrace_when_newLongerMatch_then_expiryExtendedOnlyForNewMatch() {
        String trace = "cc330000000000000000000000000003";
        writeOrdinaryBatch(trace, "user_id", "u-extend", RECEIVED, "cc33000000000001");
        writer.copyImportant(
                List.of(copy(
                        trace,
                        RECEIVED,
                        RECEIVED,
                        List.of(match(RULE_A, "short", RECEIVED.plus(Duration.ofHours(1)))))),
                NOW);

        writer.copyImportant(
                List.of(copy(
                        trace, RECEIVED, RECEIVED, List.of(match(RULE_B, "long", RECEIVED.plus(Duration.ofHours(3)))))),
                NOW.plusSeconds(60));
        UUID traceId = DomainIds.traceId(trace).toUuid();
        assertThat(probe.instant(
                        "SELECT expires_at FROM tc.important_trace WHERE trace_id = :id", Map.of("id", traceId)))
                .isEqualTo(RECEIVED.plus(Duration.ofHours(3)));

        // повторная вставка того же совпадения срок не двигает
        writer.copyImportant(
                List.of(copy(
                        trace,
                        RECEIVED,
                        RECEIVED,
                        List.of(match(RULE_A, "short", RECEIVED.plus(Duration.ofHours(1)))))),
                NOW.plusSeconds(120));
        assertThat(probe.instant(
                        "SELECT expires_at FROM tc.important_trace WHERE trace_id = :id", Map.of("id", traceId)))
                .isEqualTo(RECEIVED.plus(Duration.ofHours(3)));
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace_rule_match WHERE trace_id = :id",
                        Map.of("id", traceId)))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("неистёкшие трейсы находятся, истёкшие — нет")
    void given_expiredAndFreshTraces_when_findUnexpired_then_onlyFreshReturned() {
        String expiredTrace = "cc330000000000000000000000000004";
        String freshTrace = "cc330000000000000000000000000005";
        writeOrdinaryBatch(expiredTrace, "user_id", "u-expired", RECEIVED, "cc33000000000001");
        writeOrdinaryBatch(freshTrace, "user_id", "u-fresh", RECEIVED, "cc33000000000001");
        writer.copyImportant(
                List.of(
                        copy(
                                expiredTrace,
                                RECEIVED,
                                RECEIVED,
                                List.of(match(RULE_A, "short", RECEIVED.plus(Duration.ofHours(1))))),
                        copy(
                                freshTrace,
                                RECEIVED,
                                RECEIVED,
                                List.of(match(RULE_B, "long", RECEIVED.plus(Duration.ofDays(1)))))),
                NOW);
        UUID expiredId = DomainIds.traceId(expiredTrace).toUuid();
        UUID freshId = DomainIds.traceId(freshTrace).toUuid();

        Map<UUID, Instant> unexpired =
                writer.findUnexpiredTraceFirstReceived(List.of(expiredId, freshId), RECEIVED.plus(Duration.ofHours(2)));

        assertThat(unexpired).containsOnlyKeys(freshId);
        assertThat(unexpired.get(freshId)).isEqualTo(RECEIVED);
    }

    @Test
    @DisplayName("кандидаты backfill: все критерии через AND, страницы по курсору")
    void given_criteria_when_findMatchingTraceIds_then_andSemanticsAndKeyset() {
        String bothTrace = "cc330000000000000000000000000006";
        String singleTrace = "cc330000000000000000000000000007";
        writeOrdinaryBatch(bothTrace, "user_id", "u-criteria", RECEIVED, "cc33000000000001", "client_id", "web");
        writeOrdinaryBatch(singleTrace, "user_id", "u-criteria", RECEIVED, "cc33000000000001");
        List<KeyValue> both = List.of(new KeyValue("user_id", "u-criteria"), new KeyValue("client_id", "web"));

        List<UUID> firstPage = writer.findMatchingTraceIds(both, new UUID(0L, 0L), 10);

        assertThat(firstPage).containsExactly(DomainIds.traceId(bothTrace).toUuid());
        assertThat(writer.findMatchingTraceIds(both, firstPage.getFirst(), 10)).isEmpty();
        assertThat(writer.findMatchingTraceIds(List.of(new KeyValue("user_id", "u-criteria")), new UUID(0L, 0L), 10))
                .containsExactlyInAnyOrder(
                        DomainIds.traceId(bothTrace).toUuid(),
                        DomainIds.traceId(singleTrace).toUuid());
    }

    @Test
    @DisplayName("статистика трейса: границы времени приёма и признак ошибки по спанам")
    void given_errorAndSuccessSpans_when_findTraceStats_then_minMaxAndError() {
        String trace = "cc330000000000000000000000000008";
        writeOrdinaryBatch(trace, "user_id", "u-stats", RECEIVED, "cc33000000000001");
        writeOrdinaryBatch(trace, "user_id", "u-stats", RECEIVED.plus(Duration.ofMinutes(5)), "cc33000000000002", true);
        UUID traceId = DomainIds.traceId(trace).toUuid();

        Map<UUID, TraceStats> stats = writer.findTraceStats(List.of(traceId));

        assertThat(stats.get(traceId).firstReceivedAt()).isEqualTo(RECEIVED);
        assertThat(stats.get(traceId).lastReceivedAt()).isEqualTo(RECEIVED.plus(Duration.ofMinutes(5)));
        assertThat(stats.get(traceId).hasErrors()).isTrue();
    }

    @Test
    @DisplayName("очистка удаляет только истёкшие трейсы каскадом и их осиротевшие ресурсы")
    void given_expiredAndFreshTraces_when_cleanup_then_onlyExpiredRemoved() {
        String expiredTrace = "cc330000000000000000000000000009";
        String freshTrace = "cc33000000000000000000000000000a";
        writeOrdinaryBatch(expiredTrace, "user_id", "u-cleanup-expired", RECEIVED, "cc33000000000001");
        writeOrdinaryBatch(freshTrace, "user_id", "u-cleanup-fresh", RECEIVED, "cc33000000000001");
        writer.copyImportant(
                List.of(
                        copy(
                                expiredTrace,
                                RECEIVED,
                                RECEIVED,
                                List.of(match(RULE_A, "short", RECEIVED.plus(Duration.ofHours(1))))),
                        copy(
                                freshTrace,
                                RECEIVED,
                                RECEIVED,
                                List.of(match(RULE_B, "long", RECEIVED.plus(Duration.ofDays(1)))))),
                NOW);
        UUID expiredId = DomainIds.traceId(expiredTrace).toUuid();
        UUID freshId = DomainIds.traceId(freshTrace).toUuid();
        long resourceExpired = resourceHashOf(expiredId);
        long resourceFresh = resourceHashOf(freshId);
        assertThat(resourceExpired).isNotEqualTo(resourceFresh);
        Instant cleanupTime = RECEIVED.plus(Duration.ofHours(2));

        int expired = writer.deleteExpired(cleanupTime, 100);
        int orphaned = writer.deleteOrphanedResources(100);

        assertThat(expired).isEqualTo(1);
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace WHERE trace_id = :id",
                        Map.of("id", expiredId)))
                .isZero();
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_span WHERE trace_id = :id",
                        Map.of("id", expiredId)))
                .isZero();
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace_rule_match WHERE trace_id = :id",
                        Map.of("id", expiredId)))
                .isZero();
        assertThat(orphaned).isEqualTo(1);
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_resource WHERE resource_hash = :hash",
                        Map.of("hash", resourceExpired)))
                .isZero();
        // свежий трейс со всеми частями и ресурсом остался
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_trace WHERE trace_id = :id",
                        Map.of("id", freshId)))
                .isEqualTo(1);
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_span WHERE trace_id = :id",
                        Map.of("id", freshId)))
                .isEqualTo(1);
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.important_resource WHERE resource_hash = :hash",
                        Map.of("hash", resourceFresh)))
                .isEqualTo(1);
    }

    /** Пишет обычный пакет с одним спаном и поисковым атрибутом боевым писателем. */
    private void writeOrdinaryBatch(String traceIdHex, String key, String value, Instant receivedAt, String spanIdHex) {
        writeOrdinaryBatch(traceIdHex, key, value, receivedAt, spanIdHex, false, null, null);
    }

    private void writeOrdinaryBatch(
            String traceIdHex,
            String key,
            String value,
            Instant receivedAt,
            String spanIdHex,
            String secondKey,
            String secondValue) {
        writeOrdinaryBatch(traceIdHex, key, value, receivedAt, spanIdHex, false, secondKey, secondValue);
    }

    private void writeOrdinaryBatch(
            String traceIdHex, String key, String value, Instant receivedAt, String spanIdHex, boolean error) {
        writeOrdinaryBatch(traceIdHex, key, value, receivedAt, spanIdHex, error, null, null);
    }

    private void writeOrdinaryBatch(
            String traceIdHex,
            String key,
            String value,
            Instant receivedAt,
            String spanIdHex,
            boolean error,
            String secondKey,
            String secondValue) {
        new TestPartitions(partitions).ensure(receivedAt.minus(WIDTH), receivedAt.plus(Duration.ofHours(1)), WIDTH);
        var attributesBuilder = secondKey == null
                ? attributes().put(key, value)
                : attributes().put(key, value).put(secondKey, secondValue);
        SpanBuilder spanBuilder = aSpan().traceId(DomainIds.traceId(traceIdHex))
                .spanId(spanIdHex)
                .start(receivedAt.minusSeconds(1))
                .attributes(attributesBuilder.build());
        if (error) {
            spanBuilder.status(new SpanStatus(StatusCode.ERROR, "boom"));
        }
        Span span = spanBuilder.build();
        spanWriter.write(aBatch().receivedAt(receivedAt)
                .searchableKeys(secondKey == null ? new String[] {key} : new String[] {key, secondKey})
                // ресурс у каждого трейса свой, чтобы очистка осиротевших ресурсов была различимой
                .span(span, "svc-" + traceIdHex.substring(28))
                .build());
    }

    private long resourceHashOf(UUID traceId) {
        Long hash = probe.scalar(
                Long.class,
                "SELECT DISTINCT resource_hash FROM tc.important_span WHERE trace_id = :id",
                Map.of("id", traceId));
        if (hash == null) {
            throw new IllegalStateException("important span is missing for " + traceId);
        }
        return hash;
    }

    private static ImportantTraceCopy copy(
            String traceIdHex, Instant firstReceivedAt, Instant lastReceivedAt, List<RuleMatch> matches) {
        return new ImportantTraceCopy(
                DomainIds.traceId(traceIdHex).toUuid(), firstReceivedAt, lastReceivedAt, false, matches);
    }

    private static RuleMatch match(UUID ruleId, String ruleName, Instant expiresAt) {
        return new RuleMatch(ruleId, ruleName, expiresAt);
    }
}
