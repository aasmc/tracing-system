package ru.aasmc.tracing.collector.opensearch.important;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantFixture.NOW;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchImportantTraceWriterIT {

    private static final UUID RULE_1 = UUID.fromString("51000000-0000-0000-0000-000000000001");
    private static final UUID RULE_2 = UUID.fromString("51000000-0000-0000-0000-000000000002");
    private static final UUID RULE_3 = UUID.fromString("51000000-0000-0000-0000-000000000003");
    private static final TraceId TRACE = TraceId.parse("51000000000000000000000000000001");
    private static final TraceId SECOND = TraceId.parse("51000000000000000000000000000002");
    private static final TraceId THIRD = TraceId.parse("51000000000000000000000000000003");

    private final OpenSearchClient client;
    private OpenSearchImportantFixture fixture;

    OpenSearchImportantTraceWriterIT(OpenSearchClient client) {
        this.client = client;
    }

    @BeforeEach
    void setUp() throws Exception {
        fixture = new OpenSearchImportantFixture(client, "tc-test-os-important-writer");
    }

    @AfterEach
    void cleanUp() throws Exception {
        fixture.close();
    }

    @Test
    @DisplayName("new/replay/multiple rules сохраняют expiry, snapshots и исходный JSON без изменения порядка")
    void registryRulesAndReplay() throws Exception {
        IngestBatch batch = batch(TRACE, "5100000000000001", NOW, "shared", "prod");
        fixture.write(batch);
        Instant firstExpiry = NOW.plusSeconds(100);
        Instant secondExpiry = NOW.plusSeconds(200);

        assertThat(fixture.writer
                        .copyImportant(List.of(copy(TRACE, NOW, NOW, false, firstExpiry, secondExpiry)), NOW)
                        .spansCopied())
                .isOne();
        fixture.refreshImportant();

        assertThat(fixture.registry(TRACE).get("expires_at").stringValue()).isEqualTo(secondExpiry.toString());
        assertThat(fixture.registry(TRACE).get("rule_matches")).hasSize(2);
        assertThat(fixture.reader.spans(TRACE, 10).getFirst().attributesJson())
                .contains("\"z\":\"last\"")
                .contains("\"a\":\"first\"");
        String attributes = fixture.reader.spans(TRACE, 10).getFirst().attributesJson();
        assertThat(attributes.indexOf("\"z\"")).isLessThan(attributes.indexOf("\"a\""));

        Instant replayExpiry = NOW.plusSeconds(900);
        assertThat(fixture.writer
                        .copyImportant(
                                List.of(new ImportantTraceCopy(
                                        TRACE.toUuid(),
                                        NOW,
                                        NOW,
                                        false,
                                        List.of(new ImportantTraceCopy.RuleMatch(
                                                RULE_1, "changed-retention", replayExpiry)))),
                                NOW.plusSeconds(1))
                        .spansCopied())
                .isZero();
        assertThat(fixture.registry(TRACE).get("expires_at").stringValue()).isEqualTo(secondExpiry.toString());
        assertThat(fixture.registry(TRACE)
                        .get("rule_matches")
                        .get(0)
                        .get("rule_name")
                        .stringValue())
                .isEqualTo("rule-one");

        assertThat(fixture.writer
                        .copyImportant(
                                List.of(new ImportantTraceCopy(
                                        TRACE.toUuid(),
                                        NOW,
                                        NOW,
                                        false,
                                        List.of(new ImportantTraceCopy.RuleMatch(RULE_3, "rule-three", replayExpiry)))),
                                NOW.plusSeconds(2))
                        .spansCopied())
                .isZero();
        assertThat(fixture.registry(TRACE).get("expires_at").stringValue()).isEqualTo(replayExpiry.toString());
        assertThat(fixture.registry(TRACE).get("rule_matches")).hasSize(3);
    }

    @Test
    @DisplayName("late span после ordinary expiry копируется в live registry и сохраняет first/hasErrors")
    void lateSpanAfterOrdinaryExpiry() throws Exception {
        fixture.write(batch(TRACE, "5100000000000001", NOW, "shared", "prod"));
        Instant expires = NOW.plusSeconds(1_000);
        fixture.writer.copyImportant(List.of(copy(TRACE, NOW, NOW, true, expires)), NOW);
        fixture.dropOrdinary(TRACE);
        IngestBatch late = batch(TRACE, "5100000000000002", NOW.plusSeconds(30), "late", "prod");

        Instant first = fixture.writer
                .findUnexpiredTraceFirstReceived(List.of(TRACE.toUuid()), NOW)
                .get(TRACE.toUuid());
        var stats = fixture.writer.findTraceStats(late, List.of(TRACE.toUuid())).get(TRACE.toUuid());
        assertThat(fixture.writer
                        .copyImportant(
                                late,
                                List.of(new ImportantTraceCopy(
                                        TRACE.toUuid(), first, stats.lastReceivedAt(), stats.hasErrors(), List.of())),
                                NOW.plusSeconds(30))
                        .spansCopied())
                .isOne();
        fixture.refreshImportant();

        assertThat(first).isEqualTo(NOW);
        assertThat(fixture.registry(TRACE).get("first_received_at").stringValue())
                .isEqualTo(NOW.toString());
        assertThat(fixture.registry(TRACE).get("last_received_at").stringValue())
                .isEqualTo(NOW.plusSeconds(30).toString());
        assertThat(fixture.registry(TRACE).get("has_errors").booleanValue()).isTrue();
        assertThat(fixture.reader.spans(TRACE, 10)).hasSize(2);
    }

    @Test
    @DisplayName("DELETING отклоняет новые children и не позволяет writer восстановить registry")
    void deletingRejectsWriter() throws Exception {
        fixture.write(batch(TRACE, "5100000000000001", NOW, "shared", "prod"));
        fixture.writer.copyImportant(List.of(copy(TRACE, NOW, NOW, false, NOW.plusSeconds(100))), NOW);
        fixture.refreshImportant();
        fixture.markDeleting(TRACE, 77);
        IngestBatch late = batch(TRACE, "5100000000000002", NOW.plusSeconds(1), "late", "prod");

        assertThatThrownBy(() -> fixture.writer.copyImportant(
                        late,
                        List.of(new ImportantTraceCopy(TRACE.toUuid(), NOW, NOW.plusSeconds(1), false, List.of())),
                        NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DELETING");
        assertThatThrownBy(() -> fixture.writer.copyImportant(
                        late,
                        List.of(new ImportantTraceCopy(
                                TRACE.toUuid(),
                                NOW,
                                NOW.plusSeconds(1),
                                false,
                                List.of(new ImportantTraceCopy.RuleMatch(
                                        RULE_3, "must-not-resurrect", NOW.plusSeconds(500))))),
                        NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DELETING");
        assertThat(fixture.registry(TRACE).get("state").stringValue()).isEqualTo("DELETING");
        assertThat(fixture.count("important-span", TRACE)).isOne();
    }

    @Test
    @DisplayName("сбой между ordinary и important Bulk восстанавливается повтором без лишнего spansCopied")
    void importantBulkFailureReplay() throws Exception {
        fixture.write(batch(TRACE, "5100000000000001", NOW, "shared", "prod"));
        fixture.deleteIndex("important-span");
        ImportantTraceCopy copy = copy(TRACE, NOW, NOW, false, NOW.plusSeconds(100));

        assertThatThrownBy(() -> fixture.writer.copyImportant(List.of(copy), NOW))
                .isInstanceOf(RuntimeException.class);
        fixture.provision();
        assertThat(fixture.writer.copyImportant(List.of(copy), NOW).spansCopied())
                .isOne();
        fixture.refreshImportant();
        assertThat(fixture.reader.spans(TRACE, 10)).hasSize(1);
        assertThat(fixture.writer.copyImportant(List.of(copy), NOW).spansCopied())
                .isZero();
    }

    @Test
    @DisplayName("backfill intersection идёт по ASC cursor без дублей и нечитаемых terms")
    void matchingIdsPaging() throws Exception {
        fixture.write(batch(TRACE, "5100000000000001", NOW, "shared", "prod"));
        fixture.write(batch(SECOND, "5100000000000002", NOW, "shared", "prod"));
        fixture.write(batch(THIRD, "5100000000000003", NOW, "other", "prod"));
        List<KeyValue> criteria = List.of(new KeyValue("client_id", "shared"), new KeyValue("env", "prod"));
        List<TraceId> expected = List.of(TRACE, SECOND).stream().sorted().toList();

        List<UUID> first = fixture.writer.findMatchingTraceIds(criteria, new UUID(0, 0), 1);
        List<UUID> second = fixture.writer.findMatchingTraceIds(criteria, first.getLast(), 2);

        assertThat(first).containsExactly(expected.getFirst().toUuid());
        assertThat(second).containsExactly(expected.get(1).toUuid());
    }

    private static ImportantTraceCopy copy(
            TraceId traceId, Instant first, Instant last, boolean errors, Instant... expiries) {
        List<UUID> rules = List.of(RULE_1, RULE_2, RULE_3);
        List<String> names = List.of("rule-one", "rule-two", "rule-three");
        List<ImportantTraceCopy.RuleMatch> matches = IntStream.range(0, expiries.length)
                .mapToObj(
                        index -> new ImportantTraceCopy.RuleMatch(rules.get(index), names.get(index), expiries[index]))
                .toList();
        return new ImportantTraceCopy(traceId.toUuid(), first, last, errors, matches);
    }

    private static IngestBatch batch(
            TraceId traceId, String spanId, Instant receivedAt, String client, String environment) {
        return aBatch().receivedAt(receivedAt)
                .searchableKeys("client_id", "env")
                .span(
                        aSpan().traceId(traceId)
                                .spanId(spanId)
                                .start(OpenSearchImportantFixture.DAY)
                                .attributes(attributes()
                                        .put("z", "last")
                                        .put("a", "first")
                                        .put("client_id", client)
                                        .put("env", environment)
                                        .build())
                                .build(),
                        "important-service")
                .build();
    }
}
