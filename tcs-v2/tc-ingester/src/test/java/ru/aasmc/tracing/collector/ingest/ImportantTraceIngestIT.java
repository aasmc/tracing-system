package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.awaitility.Awaitility;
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
import ru.aasmc.tracing.collector.ingest.partition.OrdinaryIndexMaintainer;
import ru.aasmc.tracing.collector.persistence.ImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.RuntimeSettingsRevisionRepository;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Классификация и идемпотентное копирование важных трейсов через настоящий слушатель: registry, matches,
 * spans, attributes и resources записываются в OpenSearch после ordinary Bulk. Распределённой транзакции нет,
 * поэтому повтор пакета восстанавливает частичный результат. Правила создаются под {@code tc_query}, приём —
 * под {@code tc_ingester}, как в бою.
 */
@IngesterIT
@ExtendWith(IngesterOpenSearchCleanupExtension.class)
@TestPropertySource(properties = {"tcs.ingest.topic=otlp-traces-a3", "spring.kafka.consumer.group-id=tc-ingester-a3"})
class ImportantTraceIngestIT {

    private static final String TOPIC = "otlp-traces-a3";
    private static final String GROUP = "tc-ingester-a3";

    static {
        MessagingITSupport.createTopic(TOPIC);
    }

    private final JdbcProbe probe = JdbcProbe.superuser();
    private final IngestService service;
    private final ImportantRuleRepository rules;
    private final RuntimeSettingsRevisionRepository revision;
    private final OrdinaryIndexMaintainer partitionMaintainer;
    private final MutableClock clock;
    private final MeterRegistry registry;
    private final PlatformTransactionManager transactionManager;
    private final ImportantOpenSearchProbe important;

    ImportantTraceIngestIT(
            IngestService service,
            ImportantRuleRepository rules,
            RuntimeSettingsRevisionRepository revision,
            OrdinaryIndexMaintainer partitionMaintainer,
            MutableClock clock,
            MeterRegistry registry,
            PlatformTransactionManager transactionManager,
            OpenSearchClient openSearch) {
        this.service = service;
        this.rules = rules;
        this.revision = revision;
        this.partitionMaintainer = partitionMaintainer;
        this.clock = clock;
        this.registry = registry;
        this.transactionManager = transactionManager;
        important = new ImportantOpenSearchProbe(openSearch);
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
    @DisplayName("совпавший трейс регистрируется с совпадением и копируется целиком в OpenSearch")
    void given_matchingRecord_when_consumed_then_registeredCopiedAndCounted() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        ImportantTraceRule rule = ImportantRulesFixture.insertRule(
                rules, revision, "vip-users", Duration.ofHours(2), new KeyValue("user_id", "a3-match"));
        ConsumerRecord<String, byte[]> record = OtlpRecords.singleSpan(
                "a3000000000000000000000000000001",
                "a300000000000001",
                now.minusSeconds(30),
                now,
                Map.of("user_id", "a3-match"),
                List.of("user_id"));
        double tracesBefore = counter("tcs.important.traces");
        double spansBefore = counter("tcs.important.spans");

        RecordMetadata metadata = MessagingITSupport.produce(TOPIC, record);

        UUID traceId = awaitImportantTrace("a3000000000000000000000000000001");
        MessagingITSupport.awaitCommittedOffsets(GROUP, TOPIC, List.of(metadata));
        Instant firstReceivedAt = important.firstReceivedAt(traceId);
        assertThat(important.expiresAt(traceId)).isEqualTo(firstReceivedAt.plus(Duration.ofHours(2)));
        assertThat(important.hasErrors(traceId)).isFalse();
        assertThat(important.matchCount(traceId, rule.id())).isEqualTo(1);
        assertThat(important.count("important-span", traceId)).isEqualTo(1);
        assertThat(important.attributeCount(traceId, "user_id", "a3-match")).isEqualTo(1);
        assertThat(important.concreteSpanCount(traceId)).isEqualTo(1);
        assertThat(important.count("span", traceId)).isEqualTo(1);
        assertThat(MessagingITSupport.spanCount(traceId)).isEqualTo(1);
        assertThat(important.count("important-resource", traceId)).isEqualTo(1);
        assertThat(counter("tcs.important.traces")).isEqualTo(tracesBefore + 1);
        assertThat(counter("tcs.important.spans")).isEqualTo(spansBefore + 1);
    }

    @Test
    @DisplayName("не хватает одного критерия правила — трейс не важен: критерии объединяются через AND")
    void given_oneCriterionMissing_when_consumed_then_notImportant() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        ImportantRulesFixture.insertRule(
                rules,
                revision,
                "strict",
                Duration.ofHours(2),
                new KeyValue("user_id", "a3-strict"),
                new KeyValue("client_id", "a3-strict-web"));
        ConsumerRecord<String, byte[]> record = OtlpRecords.singleSpan(
                "a3000000000000000000000000000002",
                "a300000000000002",
                now.minusSeconds(30),
                now,
                Map.of("user_id", "a3-strict"),
                List.of("user_id"));

        MessagingITSupport.produce(TOPIC, record);

        MessagingITSupport.awaitSpanRow("a3000000000000000000000000000002");
        assertThat(important.registryCount(
                        DomainIds.traceId("a3000000000000000000000000000002").toUuid()))
                .isZero();
    }

    @Test
    @DisplayName("два совпавших правила дают два совпадения, а срок — наибольший из разрешённых")
    void given_twoMatchingRules_when_consumed_then_maxExpiryAndBothMatches() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        ImportantRulesFixture.insertRule(
                rules, revision, "short", Duration.ofHours(1), new KeyValue("user_id", "a3-two"));
        ImportantRulesFixture.insertRule(
                rules, revision, "long", Duration.ofHours(3), new KeyValue("client_id", "a3-two-web"));
        ConsumerRecord<String, byte[]> record = OtlpRecords.singleSpan(
                "a3000000000000000000000000000003",
                "a300000000000003",
                now.minusSeconds(30),
                now,
                Map.of("user_id", "a3-two", "client_id", "a3-two-web"),
                List.of("user_id", "client_id"));

        MessagingITSupport.produce(TOPIC, record);

        UUID traceId = awaitImportantTrace("a3000000000000000000000000000003");
        Instant firstReceivedAt = important.firstReceivedAt(traceId);
        assertThat(important.expiresAt(traceId)).isEqualTo(firstReceivedAt.plus(Duration.ofHours(3)));
        assertThat(important.matchCount(traceId)).isEqualTo(2);
    }

    @Test
    @DisplayName("поздний спан уже важного трейса копируется после отключения правила и не продлевает срок")
    void given_ruleDisabledAfterMatch_when_lateSpanConsumed_then_copiedWithoutExtension() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        ImportantTraceRule rule = ImportantRulesFixture.insertRule(
                rules, revision, "vip-users", Duration.ofHours(2), new KeyValue("user_id", "a3-late"));
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a3000000000000000000000000000004",
                        "a300000000000004",
                        now.minusSeconds(30),
                        now,
                        Map.of("user_id", "a3-late"),
                        List.of("user_id")));
        UUID traceId = awaitImportantTrace("a3000000000000000000000000000004");

        ImportantRulesFixture.updateRule(
                rules, revision, rule, false, rule.retention().duration());
        Instant lateAt = now.plusSeconds(5);
        RecordMetadata late = MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a3000000000000000000000000000004",
                        "a300000000000005",
                        now.minusSeconds(25),
                        lateAt,
                        Map.of(),
                        List.of()));

        MessagingITSupport.awaitCommittedOffsets(GROUP, TOPIC, List.of(late));
        Awaitility.await()
                .atMost(MessagingITSupport.AWAIT)
                .untilAsserted(() ->
                        assertThat(important.count("important-span", traceId)).isEqualTo(2));
        Instant firstReceivedAt = important.firstReceivedAt(traceId);
        assertThat(important.expiresAt(traceId)).isEqualTo(firstReceivedAt.plus(Duration.ofHours(2)));
        assertThat(important.lastReceivedAt(traceId)).isEqualTo(important.lastReceivedAt(traceId));
        assertThat(important.matchCount(traceId)).isEqualTo(1);
    }

    @Test
    @DisplayName("признак ошибки липнет: поздний успешный спан его не сбрасывает")
    void given_errorSpan_when_successFollows_then_errorLatched() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        ImportantRulesFixture.insertRule(
                rules, revision, "vip-users", Duration.ofHours(2), new KeyValue("user_id", "a3-error"));
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.errorSpan(
                        "a3000000000000000000000000000005",
                        "a300000000000006",
                        now.minusSeconds(30),
                        now,
                        Map.of("user_id", "a3-error"),
                        List.of("user_id")));
        UUID traceId = awaitImportantTrace("a3000000000000000000000000000005");
        assertThat(important.hasErrors(traceId)).isTrue();

        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a3000000000000000000000000000005",
                        "a300000000000007",
                        now.minusSeconds(25),
                        now.plusSeconds(5),
                        Map.of("user_id", "a3-error"),
                        List.of("user_id")));

        Awaitility.await()
                .atMost(MessagingITSupport.AWAIT)
                .untilAsserted(() ->
                        assertThat(important.count("important-span", traceId)).isEqualTo(2));
        assertThat(important.hasErrors(traceId)).isTrue();
    }

    @Test
    @DisplayName("удаление правила не трогает уже скопированные данные")
    void given_deletedRule_when_dataCopied_then_preserved() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        ImportantTraceRule rule = ImportantRulesFixture.insertRule(
                rules, revision, "vip-users", Duration.ofHours(2), new KeyValue("user_id", "a3-deleted"));
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a3000000000000000000000000000006",
                        "a300000000000008",
                        now.minusSeconds(30),
                        now,
                        Map.of("user_id", "a3-deleted"),
                        List.of("user_id")));
        UUID traceId = awaitImportantTrace("a3000000000000000000000000000006");

        ImportantRulesFixture.deleteRule(rules, revision, rule);

        assertThat(important.registryCount(traceId)).isEqualTo(1);
        assertThat(important.matchCount(traceId)).isEqualTo(1);
        assertThat(important.count("important-span", traceId)).isEqualTo(1);
    }

    @Test
    @DisplayName("повторная доставка той же записи не создаёт дублей в долговременном хранилище")
    void given_replayedRecord_when_consumedTwice_then_noDuplicates() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        ImportantRulesFixture.insertRule(
                rules, revision, "vip-users", Duration.ofHours(2), new KeyValue("user_id", "a3-replay"));
        ConsumerRecord<String, byte[]> record = OtlpRecords.singleSpan(
                "a3000000000000000000000000000007",
                "a300000000000009",
                now.minusSeconds(30),
                now,
                Map.of("user_id", "a3-replay"),
                List.of("user_id"));

        RecordMetadata first = MessagingITSupport.produce(TOPIC, record);
        RecordMetadata second = MessagingITSupport.produce(TOPIC, record);

        UUID traceId = awaitImportantTrace("a3000000000000000000000000000007");
        MessagingITSupport.awaitCommittedOffsets(GROUP, TOPIC, List.of(first, second));
        assertThat(important.count("important-span", traceId)).isEqualTo(1);
        assertThat(important.matchCount(traceId)).isEqualTo(1);
    }

    @Test
    @DisplayName("первое совпадение поздним спаном: срок от первого приёма трейса, а ошибка раннего спана липнет")
    void given_earlyErrorSpanAndLateFirstMatch_when_consumed_then_statsFromFullTrace() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant earlyAt = now.minus(Duration.ofMinutes(40));
        Instant lateAt = now.minus(Duration.ofMinutes(10));
        ImportantRulesFixture.insertRule(
                rules, revision, "late-match", Duration.ofHours(1), new KeyValue("user_id", "a3-latematch"));
        // ранний спан без совпадения и с ошибкой: трейс ещё не важен, но уже лежит в хранилище
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.errorSpan(
                        "a3000000000000000000000000000009",
                        "a30000000000000b",
                        earlyAt.minusSeconds(30),
                        earlyAt,
                        Map.of("other", "x"),
                        List.of()));
        MessagingITSupport.awaitSpanRow("a3000000000000000000000000000009");
        // поздний спан с первым совпадением
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a3000000000000000000000000000009",
                        "a30000000000000c",
                        lateAt.minusSeconds(30),
                        lateAt,
                        Map.of("user_id", "a3-latematch"),
                        List.of("user_id")));

        UUID traceId = awaitImportantTrace("a3000000000000000000000000000009");
        // срок — от первого приёма трейса (ранний спан), а не от позднего совпадения
        assertThat(important.firstReceivedAt(traceId)).isEqualTo(earlyAt);
        assertThat(important.expiresAt(traceId)).isEqualTo(earlyAt.plus(Duration.ofHours(1)));
        assertThat(important.lastReceivedAt(traceId)).isEqualTo(lateAt);
        // ошибка раннего спана липнет к реестру, хотя совпавший спан успешен
        assertThat(important.hasErrors(traceId)).isTrue();
    }

    @Test
    @DisplayName("новое правило на старом важном трейсе продлевает срок от сохранённого первого приёма")
    void given_newRuleOnOldImportantTrace_when_matched_then_expiryFromStoredFirstReceipt() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant firstAt = now.minus(Duration.ofMinutes(40));
        Instant secondAt = now.minus(Duration.ofMinutes(10));
        ImportantRulesFixture.insertRule(
                rules, revision, "first-rule", Duration.ofHours(1), new KeyValue("user_id", "a3-oldtrace"));
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a300000000000000000000000000000a",
                        "a30000000000000d",
                        firstAt.minusSeconds(30),
                        firstAt,
                        Map.of("user_id", "a3-oldtrace"),
                        List.of("user_id")));
        UUID traceId = awaitImportantTrace("a300000000000000000000000000000a");

        // второе правило совпадает с уже важным трейсом поздним спаном
        ImportantRulesFixture.insertRule(
                rules, revision, "second-rule", Duration.ofHours(3), new KeyValue("client_id", "a3-oldtrace-web"));
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a300000000000000000000000000000a",
                        "a30000000000000e",
                        secondAt.minusSeconds(30),
                        secondAt,
                        Map.of("client_id", "a3-oldtrace-web"),
                        List.of("client_id")));

        Awaitility.await()
                .atMost(MessagingITSupport.AWAIT)
                .untilAsserted(() -> assertThat(important.matchCount(traceId)).isEqualTo(2));
        // продление — от сохранённого первого приёма трейса, а не от спана нового совпадения
        assertThat(important.expiresAt(traceId)).isEqualTo(firstAt.plus(Duration.ofHours(3)));
    }

    @Test
    @DisplayName("новое совпадение после ordinary drop: срок от сохранённого первого приёма, а не от позднего спана")
    void given_ordinaryDroppedAndNewRuleMatchesLateSpan_then_expiryFromStoredFirstReceipt() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant firstAt = now.minus(Duration.ofMinutes(40));
        Instant lateAt = now.minus(Duration.ofMinutes(10));
        ImportantRulesFixture.insertRule(
                rules, revision, "drop-first", Duration.ofHours(3), new KeyValue("user_id", "a3-drop"));
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a300000000000000000000000000000b",
                        "a30000000000000f",
                        firstAt.minusSeconds(30),
                        firstAt,
                        Map.of("user_id", "a3-drop"),
                        List.of("user_id")));
        UUID traceId = awaitImportantTrace("a300000000000000000000000000000b");

        // ordinary-строки раннего спана удаляются часовым retention, важная копия остаётся;
        // сдвиг с запасом, чтобы граница удаления накрыла партицию раннего спана при любой сетке
        clock.setInstant(now.plus(Duration.ofMinutes(35)));
        assertThat(partitionMaintainer.runOnce()).isTrue();
        assertThat(MessagingITSupport.spanCount(traceId)).isZero();
        assertThat(important.count("important-span", traceId)).isEqualTo(1);

        // поздний спан совпадает с новым правилом: срок — от сохранённого первого приёма трейса
        ImportantRulesFixture.insertRule(
                rules, revision, "drop-second", Duration.ofHours(5), new KeyValue("client_id", "a3-drop-web"));
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "a300000000000000000000000000000b",
                        "a300000000000010",
                        lateAt.minusSeconds(30),
                        lateAt,
                        Map.of("client_id", "a3-drop-web"),
                        List.of("client_id")));

        Awaitility.await()
                .atMost(MessagingITSupport.AWAIT)
                .untilAsserted(() -> assertThat(important.matchCount(traceId)).isEqualTo(2));
        assertThat(important.firstReceivedAt(traceId)).isEqualTo(firstAt);
        assertThat(important.expiresAt(traceId)).isEqualTo(firstAt.plus(Duration.ofHours(5)));
    }

    @Test
    @DisplayName("rollback JDBC не откатывает OpenSearch documents, а повтор пакета идемпотентен")
    void given_transactionRolledBack_when_ingest_then_openSearchSurvivesAndReplayIdempotent() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        ImportantRulesFixture.insertRule(
                rules, revision, "vip-users", Duration.ofHours(2), new KeyValue("user_id", "a3-rollback"));
        ConsumerRecord<String, byte[]> record = OtlpRecords.singleSpan(
                "a3000000000000000000000000000008",
                "a30000000000000a",
                now.minusSeconds(30),
                now,
                Map.of("user_id", "a3-rollback"),
                List.of("user_id"));
        UUID traceId = DomainIds.traceId("a3000000000000000000000000000008").toUuid();

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThatThrownBy(() -> tx.execute(status -> {
                    service.ingest(List.of(record));
                    throw new IllegalStateException("force rollback");
                }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("force rollback");

        assertThat(MessagingITSupport.spanCount(traceId)).isEqualTo(1);
        assertThat(important.registryCount(traceId)).isEqualTo(1);
        assertThat(important.count("important-span", traceId)).isEqualTo(1);
        service.ingest(List.of(record));
        assertThat(MessagingITSupport.spanCount(traceId)).isEqualTo(1);
        assertThat(important.count("important-span", traceId)).isEqualTo(1);
    }

    private UUID awaitImportantTrace(String traceIdHex) {
        UUID traceId = DomainIds.traceId(traceIdHex).toUuid();
        Awaitility.await()
                .atMost(MessagingITSupport.AWAIT)
                .untilAsserted(
                        () -> assertThat(important.registryCount(traceId)).isEqualTo(1));
        return traceId;
    }

    private double counter(String name) {
        Counter counter = registry.find(name).counter();
        return counter == null ? 0.0 : counter.count();
    }
}
