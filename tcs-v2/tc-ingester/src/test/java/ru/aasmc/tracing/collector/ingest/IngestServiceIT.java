package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import ru.aasmc.tracing.collector.ingest.decode.RejectionReason;
import ru.aasmc.tracing.collector.ingest.partition.OrdinaryIndexMaintainer;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.collector.testmodel.ingest.IdpOtlpRecords;
import ru.aasmc.tracing.collector.testmodel.ingest.InvalidRecords;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.collector.testmodel.ingest.RecordingDeadLetterPublisher;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Обработка пакета опроса целиком: золотые записи становятся строками, просроченные записи пропускаются,
 * записи из будущего и отравленные уходят в мёртвую очередь, её недоступность роняет пакет. Часы заморожены
 * сразу после меток золотых записей.
 */
@IngesterIT
class IngestServiceIT {

    private static final Instant NOW = Instant.parse("2026-11-28T09:20:00Z");
    private static final Duration WIDTH = Duration.ofMinutes(10);

    private final JdbcProbe probe = JdbcProbe.superuser();

    private final IngestService service;
    private final PartitionRepository partitions;
    private final RecordingDeadLetterPublisher deadLetters;
    private final MutableClock clock;
    private final OrdinaryIndexMaintainer maintainer;
    private final ImportantOpenSearchProbe important;

    IngestServiceIT(
            IngestService service,
            PartitionRepository partitions,
            RecordingDeadLetterPublisher deadLetters,
            MutableClock clock,
            OrdinaryIndexMaintainer maintainer,
            OpenSearchClient openSearch) {
        this.service = service;
        this.partitions = partitions;
        this.deadLetters = deadLetters;
        this.clock = clock;
        this.maintainer = maintainer;
        important = new ImportantOpenSearchProbe(openSearch);
    }

    @BeforeEach
    void freezeClockAndResetFixture() {
        clock.setInstant(NOW);
        deadLetters.reset();
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(NOW.minus(Duration.ofHours(1)), NOW.plus(Duration.ofHours(1)), WIDTH);
        maintainer.ensureNow();
    }

    @AfterEach
    void clearRoleAndClock() {
        TestRoles.clear();
        clock.reset();
    }

    @Test
    @DisplayName("пакет золотых записей IdP становится строками спанов, атрибутов и ресурсов")
    void given_goldenRecords_when_ingest_then_rowsWritten() {
        List<ConsumerRecord<String, byte[]>> records =
                IdpOtlpRecords.all().stream().map(IdpOtlpRecords.Golden::record).toList();

        IngestResult result = service.ingest(records);

        assertThat(result.records()).isEqualTo(3);
        assertThat(result.spans()).isEqualTo(3);
        for (IdpOtlpRecords.Golden golden : IdpOtlpRecords.all()) {
            assertThat(MessagingITSupport.spanCount(
                            DomainIds.traceId(golden.traceIdHex()).toUuid()))
                    .as(golden.name())
                    .isEqualTo(1);
        }
        assertThat(important.attributeKeys(IdpScenario.T2.toUuid()))
                .containsExactlyInAnyOrder(IdpScenario.SESSION_KEY, IdpScenario.CODE_KEY, "user_id");
        assertThat(important.ordinaryResourceCountByHash(important.ordinaryResourceHash(IdpScenario.T1.toUuid())))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("запись старше окна хранения пропускается, а свежая сохраняется")
    void given_expiredRecord_when_ingest_then_skipped() {
        ConsumerRecord<String, byte[]> expired = OtlpRecords.singleSpan(
                "cc330000000000000000000000000001",
                "cc33000000000001",
                NOW.minus(Duration.ofHours(2)),
                NOW.minus(Duration.ofHours(2)),
                Map.of("k", "v"),
                List.of("k"));
        ConsumerRecord<String, byte[]> fresh = OtlpRecords.singleSpan(
                "cc340000000000000000000000000001", "cc34000000000001", NOW.minusSeconds(30), NOW, Map.of(), List.of());
        ConsumerRecord<String, byte[]> noTimestamp = OtlpRecords.withTimestamp(
                OtlpRecords.singleSpan(
                        "cc370000000000000000000000000001",
                        "cc37000000000001",
                        NOW.minusSeconds(30),
                        NOW,
                        Map.of(),
                        List.of()),
                ConsumerRecord.NO_TIMESTAMP);

        IngestResult result = service.ingest(List.of(expired, noTimestamp, fresh));

        assertThat(result.spans()).isEqualTo(1);
        assertThat(result.expired()).isEqualTo(2);
        assertThat(MessagingITSupport.spanCount(
                        DomainIds.traceId("cc330000000000000000000000000001").toUuid()))
                .isZero();
        assertThat(MessagingITSupport.spanCount(
                        DomainIds.traceId("cc370000000000000000000000000001").toUuid()))
                .isZero();
        assertThat(MessagingITSupport.spanCount(
                        DomainIds.traceId("cc340000000000000000000000000001").toUuid()))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("запись слишком далеко в будущем уходит в мёртвую очередь и не сохраняется")
    void given_futureRecord_when_ingest_then_deadLettered() {
        ConsumerRecord<String, byte[]> future = OtlpRecords.singleSpan(
                "cc350000000000000000000000000001",
                "cc35000000000001",
                NOW.plus(Duration.ofMinutes(9)),
                NOW.plus(Duration.ofMinutes(10)),
                Map.of(),
                List.of());

        IngestResult result = service.ingest(List.of(future));

        assertThat(result.spans()).isZero();
        assertThat(result.deadLettered()).isEqualTo(1);
        assertThat(MessagingITSupport.spanCount(
                        DomainIds.traceId("cc350000000000000000000000000001").toUuid()))
                .isZero();
        assertThat(deadLetters.published()).hasSize(1);
        assertThat(deadLetters.published().getFirst().reason()).isEqualTo(RejectionReason.FUTURE_TIMESTAMP);
        assertThat(deadLetters.published().getFirst().record()).isSameAs(future);
    }

    @Test
    @DisplayName("отравленная запись уходит в мёртвую очередь, а остальной пакет записывается")
    void given_batchWithPoisonRecord_when_ingest_then_restWritten() {
        ConsumerRecord<String, byte[]> garbage = InvalidRecords.garbageBytes().record();
        ConsumerRecord<String, byte[]> nullValue = InvalidRecords.nullValue().record();
        ConsumerRecord<String, byte[]> nullHeader = IdpOtlpRecords.all().get(2).record();
        // заголовок без значения допустим в Kafka и не должен ронять разбор поисковых ключей
        nullHeader.headers().add(IngestService.SEARCHABLE_ATTRIBUTE_HEADER, null);
        List<ConsumerRecord<String, byte[]>> records = List.of(
                IdpOtlpRecords.all().getFirst().record(),
                garbage,
                nullValue,
                nullHeader,
                IdpOtlpRecords.all().get(1).record());

        IngestResult result = service.ingest(records);

        assertThat(result.records()).isEqualTo(5);
        assertThat(result.spans()).isEqualTo(3);
        assertThat(result.deadLettered()).isEqualTo(2);
        assertThat(MessagingITSupport.spanCount(IdpScenario.T1.toUuid())).isEqualTo(1);
        assertThat(MessagingITSupport.spanCount(IdpScenario.T2.toUuid())).isEqualTo(1);
        assertThat(MessagingITSupport.spanCount(IdpScenario.T3.toUuid())).isEqualTo(1);
        assertThat(deadLetters.published()).hasSize(2);
        assertThat(deadLetters.published().getFirst().reason()).isEqualTo(RejectionReason.UNDECODABLE);
        assertThat(deadLetters.published().getFirst().record().value()).isEqualTo(garbage.value());
        assertThat(deadLetters.published().getFirst().detail()).isNotBlank();
        assertThat(deadLetters.published().get(1).record().value()).isNull();
        assertThat(deadLetters.published().get(1).detail()).isEqualTo("record value is null");
    }

    @Test
    @DisplayName("отрицательные счётчики и неположительные пределы индексирования отклоняются")
    void given_invalidNumbers_when_constructed_then_illegalArgument() {
        assertThatThrownBy(() -> new IngestResult(-1, 0, 0, 0, 0, 0, 0, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IngesterProperties.Indexing(List.of(), 0, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IngesterProperties.Indexing(null, 1, 1)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new IngesterProperties.Retention(
                        Duration.ofHours(1),
                        Duration.ofMinutes(10),
                        Duration.ofMinutes(30),
                        Duration.ofMinutes(1),
                        Duration.ZERO,
                        Duration.ofMinutes(1),
                        Duration.ofMinutes(10)))
                .isInstanceOf(IllegalArgumentException.class);
        // таймаут блокировки меньше миллисекунды PostgreSQL округлил бы до нуля — отклоняется при связывании
        assertThatThrownBy(() -> new IngesterProperties.Retention(
                        Duration.ofHours(1),
                        Duration.ofMinutes(10),
                        Duration.ofMinutes(30),
                        Duration.ofMinutes(1),
                        Duration.ofNanos(500_000),
                        Duration.ofMinutes(1),
                        Duration.ofMinutes(10)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("недоступная мёртвая очередь роняет весь пакет, и ничего не записывается")
    void given_deadLetterQueueDown_when_ingest_then_batchFailsAndNothingWritten() {
        deadLetters.failWith(new IllegalStateException("dlq is down"));
        ConsumerRecord<String, byte[]> valid = OtlpRecords.singleSpan(
                "cc360000000000000000000000000001", "cc36000000000001", NOW.minusSeconds(30), NOW, Map.of(), List.of());

        assertThatThrownBy(() -> service.ingest(
                        List.of(valid, InvalidRecords.garbageBytes().record())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("dlq");

        assertThat(MessagingITSupport.spanCount(
                        DomainIds.traceId("cc360000000000000000000000000001").toUuid()))
                .isZero();
    }
}
