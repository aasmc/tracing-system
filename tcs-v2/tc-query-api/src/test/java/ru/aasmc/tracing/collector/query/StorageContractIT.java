package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.Conflicts;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.Refresh;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsWidget;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperation;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperationDefinition;
import ru.aasmc.tracing.collector.domain.operation.DefinitionFingerprint;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.operation.OperationLinker;
import ru.aasmc.tracing.collector.domain.operation.WalkStart;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanKind;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.codec.DocumentIds;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.collector.persistence.AnalyticsWidgetRepository;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.OperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.OtlpJson;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.ProjectionCheckpoint;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.StoredOperation;
import ru.aasmc.tracing.collector.persistence.TraceAttributeLinks;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;
import ru.aasmc.tracing.testinfra.TestRoles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** Эталонный REST-контракт OpenSearch, целиком управляемый версионируемой JSON-фикстурой. */
@QueryApiIT(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "tcs.query.statement-timeout=500ms",
            "tc.test.opensearch-timeout=true",
            "tcs.business-operations.definitions[0].name=contract.login",
            "tcs.business-operations.definitions[0].description=Golden merged login",
            "tcs.business-operations.definitions[0].keys[0]=contract.session",
            "tcs.business-operations.definitions[0].keys[1]=contract.code",
            "tcs.business-operations.definitions[1].name=contract.never",
            "tcs.business-operations.definitions[1].keys[0]=contract.never"
        })
@AutoConfigureTestRestTemplate
class StorageContractIT {

    private static final String ROOT = "/storage-contract/";
    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final String LOGIN = "contract.login";
    private static final TraceId TRACE_A = TraceId.parse("f0000000000000000000000000000001");
    private static final TraceId TRACE_B = TraceId.parse("00000000000000000000000000000002");
    private static final TraceId TRACE_C = TraceId.parse("7ffffffffffffffffffffffffffffff3");
    private static final TraceId TRACE_D = TraceId.parse("80000000000000000000000000000004");
    private static final TraceId BRIDGE = TraceId.parse("40000000000000000000000000000005");
    private static final UUID FOREIGN_TRACE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID FOREIGN_WIDGET = UUID.fromString("d1000000-0000-0000-0000-000000000001");
    private static final UUID FOREIGN_OPERATION = UUID.fromString("d1000000-0000-0000-0000-000000000002");
    private static final String FOREIGN_DEFINITION = "foreign.isolation";

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final OpenSearchClient openSearch;
    private final ObjectMapper mapper;
    private final SpanBatchWriter writer;
    private final ImportantTraceWriter importantWriter;
    private final PartitionRepository partitions;
    private final OperationProjectionRepository projection;
    private final BusinessOperationDefinition loginDefinition;
    private final OperationLinker linker;
    private final OperationWorkRequestRepository workRequests;
    private final AnalyticsWidgetRepository widgets;
    private final MutableClock clock;
    private final JsonNode dataset;
    private final JsonNode expected;
    private final Instant day;
    private final Instant now;
    private final Instant receivedAt;
    private final Instant lateReceivedAt;
    private final Instant expiresAt;

    StorageContractIT(
            TestRestTemplate rest,
            TestJwtIssuer issuer,
            OpenSearchClient openSearch,
            ObjectMapper mapper,
            SpanBatchWriter writer,
            ImportantTraceWriter importantWriter,
            PartitionRepository partitions,
            OperationProjectionRepository projection,
            BusinessOperationProperties operationDefinitions,
            TraceAttributeLinks attributeLinks,
            OperationWorkRequestRepository workRequests,
            AnalyticsWidgetRepository widgets,
            MutableClock clock) {
        this.rest = rest;
        this.issuer = issuer;
        this.openSearch = openSearch;
        this.mapper = mapper;
        this.writer = writer;
        this.importantWriter = importantWriter;
        this.partitions = partitions;
        this.projection = projection;
        loginDefinition = operationDefinitions.definition(LOGIN).orElseThrow();
        linker = new OperationLinker(attributeLinks, operationDefinitions.walkLimits());
        this.workRequests = workRequests;
        this.widgets = widgets;
        this.clock = clock;
        dataset = resource(mapper, "golden-dataset.json");
        expected = resource(mapper, "expected/rest.json");
        day = instant("day");
        now = instant("now");
        receivedAt = instant("receivedAt");
        lateReceivedAt = instant("lateReceivedAt");
        expiresAt = instant("expiresAt");
    }

    @BeforeEach
    void setUp() {
        cleanUp();
        clock.setInstant(now);
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(day.minus(WIDTH), now.plus(Duration.ofHours(2)), WIDTH);
        TestRoles.asQuery();
    }

    @AfterEach
    void tearDown() {
        cleanUp();
        clock.reset();
    }

    @Test
    @DisplayName("эталонный набор сохраняет точный storage и REST контракт всех операций чтения")
    void given_goldenDataset_when_publicReadEndpointsCalled_then_exactStorageAndRestContract() {
        seedGoldenDataset();
        Map<String, String> dynamic = resourceHashes();
        StoredOperation merged = projection
                .findByCorrelation(LOGIN, new KeyValue("contract.session", "session-a"))
                .orElseThrow();
        dynamic.put("mergedOperationId", merged.id().toString());
        dynamic.put(
                "standaloneOperationId",
                operationId("contract.session", "session-d").toString());
        dynamic.put(
                "ordinaryCursor",
                Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(TRACE_C.toHex().getBytes(StandardCharsets.UTF_8)));
        dynamic.put(
                "importantCursor",
                Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(TRACE_D.toHex().getBytes(StandardCharsets.UTF_8)));

        JsonNode typed = getJson("/api/v2/traces?" + typedCriteria(), HttpStatus.OK);
        assertJson("ordinaryTypedSearch", typed, dynamic);
        JsonNode ordinaryFirst = getJson(
                "/api/v2/traces?attr.contract.page=visible&from=" + day + "&to=" + now + "&limit=2", HttpStatus.OK);
        assertJson("ordinaryFirstPage", ordinaryFirst, dynamic);
        assertThat(ordinaryFirst.get("nextCursor").asString()).isEqualTo(dynamic.get("ordinaryCursor"));
        JsonNode ordinaryNext = getJson(
                "/api/v2/traces?attr.contract.page=visible&from=" + day + "&to=" + now + "&limit=2&cursor="
                        + ordinaryFirst.get("nextCursor").asString(),
                HttpStatus.OK);
        assertJson("ordinaryNextPage", ordinaryNext, dynamic);
        assertJson(
                "ordinaryEmptyPage",
                getJson("/api/v2/traces?attr.contract.page=absent&from=" + day + "&to=" + now, HttpStatus.OK),
                dynamic);

        assertJson("attributeKeys", selectContractKeys(getJson("/api/v2/attribute-keys", HttpStatus.OK)), dynamic);
        assertJson(
                "attributeValues",
                getJson("/api/v2/analytics/attribute-values?key=contract.multi&limit=3", HttpStatus.OK),
                dynamic);
        assertJson(
                "attributeValuePrefix",
                getJson("/api/v2/analytics/attribute-values?key=contract.multi&prefix=ga", HttpStatus.OK),
                dynamic);
        assertJson("analyticsOptions", getJson("/api/v2/analytics/options", HttpStatus.OK), dynamic);
        assertAnalyticsContract(dynamic);
        assertJson("operationDefinitions", getJson("/api/v2/business-operation-definitions", HttpStatus.OK), dynamic);

        dropOrdinaryAfterProjection();
        assertJson("trace", getJson("/api/v2/traces/" + TRACE_A, HttpStatus.OK), dynamic);
        assertJson("spanMatches", getJson("/api/v2/spans/1111111111111111", HttpStatus.OK), dynamic);
        assertJson("emptySpanMatches", getJson("/api/v2/spans/2222222222222222", HttpStatus.OK), dynamic);
        JsonNode importantFirst = getJson(
                "/api/v2/important-traces?attr.contract.important=visible&from=" + day + "&to=" + now + "&limit=2",
                HttpStatus.OK);
        assertJson("importantFirstPage", importantFirst, dynamic);
        JsonNode importantNext = getJson(
                "/api/v2/important-traces?attr.contract.important=visible&from=" + day + "&to=" + now
                        + "&limit=2&cursor=" + importantFirst.get("nextCursor").asString(),
                HttpStatus.OK);
        assertJson("importantNextPage", importantNext, dynamic);
        assertJson(
                "importantEmptyPage",
                getJson("/api/v2/important-traces?attr.contract.important=absent", HttpStatus.OK),
                dynamic);
        assertJson("importantStats", getJson("/api/v2/important-traces/stats?window=PT24H", HttpStatus.OK), dynamic);
        assertJson(
                "importantStatsEmpty",
                getJson(
                        "/api/v2/important-traces/stats?window=PT24H&ruleId=c1000000-0000-0000-0000-000000000999",
                        HttpStatus.OK),
                dynamic);

        dynamic.put("importantOperationCursor", operationCursor(merged.startedAt(), merged.id()));
        JsonNode operationFirst =
                getJson("/api/v2/important-operations?definition=contract.login&limit=1", HttpStatus.OK);
        assertJson("importantOperationsFirst", operationFirst, dynamic);
        JsonNode operationNext = getJson(
                "/api/v2/important-operations?definition=contract.login&limit=1&cursor="
                        + operationFirst.get("nextCursor").asString(),
                HttpStatus.OK);
        assertJson("importantOperationsNext", operationNext, dynamic);
        assertJson(
                "importantOperationsErrors",
                getJson("/api/v2/important-operations?definition=contract.login&errorsOnly=true", HttpStatus.OK),
                dynamic);
        assertJson(
                "importantOperationsEmpty",
                getJson("/api/v2/important-operations?from=" + now + "&to=" + now.plusSeconds(1), HttpStatus.OK),
                dynamic);
        assertJson(
                "businessOperation",
                getJson(
                        "/api/v2/business-operations/contract.login?key=contract.session&value=session-a",
                        HttpStatus.OK),
                dynamic);
        assertJson(
                "traceOperations",
                getJson("/api/v2/traces/" + TRACE_A + "/business-operations", HttpStatus.OK),
                dynamic);
        assertJson(
                "emptyBusinessOperation",
                getJson("/api/v2/business-operations/contract.login?key=contract.session&value=absent", HttpStatus.OK),
                dynamic);
        assertJson(
                "traceNotFound",
                getJson("/api/v2/traces/00000000000000000000000000000099", HttpStatus.NOT_FOUND),
                dynamic);
        assertJson(
                "unknownDefinition",
                getJson("/api/v2/business-operations/absent?key=a&value=b", HttpStatus.NOT_FOUND),
                dynamic);

        clock.setInstant(expiresAt);
        assertJson("expiredImportantSearch", getJson("/api/v2/important-traces", HttpStatus.OK), dynamic);
        assertJson("expiredImportantOperations", getJson("/api/v2/important-operations", HttpStatus.OK), dynamic);
        assertJson("expiredTrace", getJson("/api/v2/traces/" + TRACE_A, HttpStatus.NOT_FOUND), dynamic);
    }

    @Test
    @DisplayName("настройки сохраняют точный CRUD JSON и отклоняют устаревшие версии")
    void given_settingsRequests_when_crudAndStaleVersions_then_exactResponses() {
        seedInitialBatch();
        ResponseEntity<String> widgetCreated =
                exchange("/api/v2/analytics/widgets", HttpMethod.POST, issuer.admin(), """
                {"name":"contract-settings-widget","metricType":"TRACES","definitionName":null,
                 "groupByKey":null,"position":0,"enabled":true,
                 "criteria":[{"key":"contract.criteria","value":"alpha"}]}
                """);
        String widgetId = mapper.readTree(widgetCreated.getBody()).get("id").asString();
        Map<String, String> dynamic = new LinkedHashMap<>();
        dynamic.put("widgetId", widgetId);
        assertResponse("widgetCreated", widgetCreated, HttpStatus.CREATED, dynamic);
        clock.advance(Duration.ofSeconds(1));
        String widgetUpdate = """
                {"name":"contract-settings-widget-updated","metricType":"TRACES","definitionName":null,
                 "groupByKey":"contract.multi","position":2,"enabled":false,"version":%d,
                 "criteria":[{"key":"contract.criteria","value":"beta"},
                             {"key":"contract.criteria","value":"alpha"}]}
                """;
        assertResponse(
                "widgetUpdated",
                exchange(
                        "/api/v2/analytics/widgets/" + widgetId,
                        HttpMethod.PUT,
                        issuer.admin(),
                        widgetUpdate.formatted(1)),
                HttpStatus.OK,
                dynamic);
        assertResponse(
                "widgetListEntry",
                new ResponseEntity<>(
                        selectById(getJson("/api/v2/analytics/widgets", HttpStatus.OK), widgetId)
                                .toString(),
                        HttpStatus.OK),
                HttpStatus.OK,
                dynamic);
        assertResponse(
                "widgetStaleUpdate",
                exchange(
                        "/api/v2/analytics/widgets/" + widgetId,
                        HttpMethod.PUT,
                        issuer.admin(),
                        widgetUpdate.formatted(1)),
                HttpStatus.CONFLICT,
                dynamic);
        assertResponse(
                "widgetStaleDelete",
                exchange(
                        "/api/v2/analytics/widgets/" + widgetId + "?version=1",
                        HttpMethod.DELETE,
                        issuer.admin(),
                        null),
                HttpStatus.CONFLICT,
                dynamic);
        assertResponse(
                "widgetDeleted",
                exchange(
                        "/api/v2/analytics/widgets/" + widgetId + "?version=2",
                        HttpMethod.DELETE,
                        issuer.admin(),
                        null),
                HttpStatus.NO_CONTENT,
                dynamic);
        assertResponse(
                "widgetNotFound",
                exchange(
                        "/api/v2/analytics/widgets/" + widgetId + "?version=2",
                        HttpMethod.DELETE,
                        issuer.admin(),
                        null),
                HttpStatus.NOT_FOUND,
                dynamic);

        ResponseEntity<String> ruleCreated = exchange("/api/v2/important-rules", HttpMethod.POST, issuer.admin(), """
                {"name":"contract-settings-rule","retention":"PT24H","enabled":true,
                 "criteria":[{"key":"contract.criteria","value":"alpha"}]}
                """);
        String ruleId = mapper.readTree(ruleCreated.getBody()).get("id").asString();
        dynamic.put("ruleId", ruleId);
        assertResponse("ruleCreated", ruleCreated, HttpStatus.CREATED, dynamic);
        clock.advance(Duration.ofSeconds(1));
        String ruleUpdate = """
                {"name":"contract-settings-rule-updated","retention":"PT48H","enabled":false,"version":%d,
                 "criteria":[{"key":"contract.criteria","value":"beta"},
                             {"key":"contract.criteria","value":"alpha"}]}
                """;
        assertResponse(
                "ruleUpdated",
                exchange("/api/v2/important-rules/" + ruleId, HttpMethod.PUT, issuer.admin(), ruleUpdate.formatted(1)),
                HttpStatus.OK,
                dynamic);
        assertResponse(
                "ruleListEntry",
                new ResponseEntity<>(
                        selectById(getJson("/api/v2/important-rules", HttpStatus.OK), ruleId)
                                .toString(),
                        HttpStatus.OK),
                HttpStatus.OK,
                dynamic);
        assertResponse(
                "ruleStaleUpdate",
                exchange("/api/v2/important-rules/" + ruleId, HttpMethod.PUT, issuer.admin(), ruleUpdate.formatted(1)),
                HttpStatus.CONFLICT,
                dynamic);
        assertResponse(
                "ruleStaleDelete",
                exchange("/api/v2/important-rules/" + ruleId + "?version=1", HttpMethod.DELETE, issuer.admin(), null),
                HttpStatus.CONFLICT,
                dynamic);
        assertResponse(
                "ruleDeleted",
                exchange("/api/v2/important-rules/" + ruleId + "?version=2", HttpMethod.DELETE, issuer.admin(), null),
                HttpStatus.NO_CONTENT,
                dynamic);
        assertResponse(
                "ruleNotFound",
                exchange("/api/v2/important-rules/" + ruleId + "?version=2", HttpMethod.DELETE, issuer.admin(), null),
                HttpStatus.NOT_FOUND,
                dynamic);
    }

    @Test
    @DisplayName("посторонние виджеты, pending работа и проекция не влияют на golden drain и не изменяются")
    void given_foreignState_when_goldenDatasetProcessed_then_isolatedAndForeignStateUntouched() {
        seedForeignIsolationData();

        seedGoldenDataset();

        JsonNode analytics = getJson("/api/v2/analytics?window=PT1H", HttpStatus.OK);
        assertThat(analytics.get("results"))
                .anySatisfy(result -> assertThat(result.get("id").asString()).isEqualTo(FOREIGN_WIDGET.toString()));
        assertAnalyticsContract(Map.of());
        JsonNode work = workDocument(FOREIGN_TRACE);
        assertThat(work.get("request_version").longValue()).isEqualTo(7L);
        assertThat(work.get("processed_version").isNull()).isTrue();
        assertThat(widgets.findById(FOREIGN_WIDGET))
                .hasValueSatisfying(widget -> assertThat(widget.enabled()).isTrue());
        assertThat(countOperations(FOREIGN_DEFINITION)).isOne();

        cleanUp();

        List<UUID> cleanedWidgets = new ArrayList<>(widgetIds());
        cleanedWidgets.add(FOREIGN_WIDGET);
        cleanedWidgets.forEach(id -> assertThat(widgets.findById(id)).isEmpty());
        assertThat(countOperations(LOGIN)).isZero();
        assertThat(countOperations(FOREIGN_DEFINITION)).isZero();
        assertThat(count("tc.operation_work_request", allTraceIds())).isZero();
        assertThat(count("tc.operation_work_request", List.of(FOREIGN_TRACE))).isZero();
    }

    @Test
    @DisplayName("OpenSearch timed_out возвращает точный ответ таймаута без частичных данных")
    void given_openSearchTimeout_when_searched_then_queryTimeoutProblem() {
        TestRoles.clear();
        TimeoutOpenSearchClient.timeoutSearches();
        try {
            assertResponse(
                    "queryTimeout",
                    exchange("/api/v2/traces?attr.contract.page=visible", HttpMethod.GET, issuer.reader(), null),
                    HttpStatus.SERVICE_UNAVAILABLE,
                    Map.of());
        } finally {
            TimeoutOpenSearchClient.reset();
        }
    }

    @Test
    @DisplayName("частичный shard failure явно отложен до настоящего OpenSearch и запрещает успешный частичный ответ")
    void given_deferredShardCase_when_fixtureRead_then_partialSuccessForbidden() {
        JsonNode deferred = dataset.get("deferredCases").get(0);
        JsonNode contract = expected.get("deferredPartialShard");
        assertThat(deferred.get("id").asString()).isEqualTo(contract.get("id").asString());
        assertThat(deferred.get("backend").asString()).isEqualTo("OpenSearch");
        assertThat(deferred.get("expected").asString()).isEqualTo("NO_SUCCESSFUL_PARTIAL_RESPONSE");
        assertThat(contract.get("executableAgainstPostgreSQL").asBoolean()).isFalse();
        assertThat(contract.get("httpSuccessAllowed").asBoolean()).isFalse();
        assertThat(contract.get("partialResultsVisible").asBoolean()).isFalse();
    }

    private void seedForeignIsolationData() {
        widgets.insert(new AnalyticsWidget(
                FOREIGN_WIDGET,
                "foreign-isolation-widget",
                AnalyticsMetricType.TRACES,
                null,
                null,
                99,
                true,
                1,
                now,
                now,
                List.of()));
        for (int version = 0; version < 7; version++) {
            workRequests.request(List.of(FOREIGN_TRACE), receivedAt);
        }
        seedForeignOperation();
    }

    /** Создаёт postороннюю operation только в OpenSearch, без SQL dual write в golden fixture. */
    private void seedForeignOperation() {
        ObjectNode source = mapper.createObjectNode();
        source.put("schema_version", 1);
        source.put("id", FOREIGN_OPERATION.toString());
        source.put("definition_name", FOREIGN_DEFINITION);
        source.put("definition_fingerprint", "foreign");
        source.put("generation", 1);
        source.putArray("primary_values").add("foreign");
        source.put("started_at", day.toString());
        source.put("ended_at", day.plusSeconds(1).toString());
        source.put("has_errors", false);
        source.put("truncated", false);
        source.put("partial", false);
        source.put("updated_at", "2000-01-01T00:00:00Z");
        source.putNull("important_expires_at");
        source.putNull("merged_into");
        source.put("fencing_token", 0);
        source.putArray("members");
        source.putArray("correlations");
        try {
            openSearch.index(index -> index.index("tc-operation-v1")
                    .id(FOREIGN_OPERATION.toString())
                    .document(source)
                    .refresh(Refresh.WaitFor));
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot seed foreign OpenSearch operation", exception);
        }
    }

    private void seedGoldenDataset() {
        seedInitialBatch();
        drainOwnedWork(List.of(TRACE_A, TRACE_B, TRACE_C, TRACE_D), receivedAt);
        UUID firstOperation = operationId("contract.session", "session-a");
        UUID secondOperation = operationId("contract.code", "code-b");
        assertThat(firstOperation).isNotEqualTo(secondOperation);

        writeBatch("late", true);
        writeOverflow();
        TestRoles.asQuery();
        drainOwnedWork(List.of(TRACE_A, TRACE_B, BRIDGE, TRACE_D), lateReceivedAt);
        StoredOperation merged = projection
                .findByCorrelation(LOGIN, new KeyValue("contract.session", "session-a"))
                .orElseThrow();
        assertThat(merged.id())
                .isEqualTo(firstOperation.compareTo(secondOperation) < 0 ? firstOperation : secondOperation);
        assertThat(merged.memberIds()).containsExactlyInAnyOrder(TRACE_A, TRACE_B, BRIDGE);
        assertThat(merged.primaryValues()).containsExactly("session-a", "session-b");
        assertThat(projection.findByCorrelation(LOGIN, new KeyValue("contract.code", "code-b")))
                .contains(merged);

        List<ImportantTraceCopy> copies = new ArrayList<>();
        dataset.get("importantTraces").forEach(item -> {
            JsonNode span = span(item.get("spanKey").asString());
            copies.add(new ImportantTraceCopy(
                    TraceId.parse(span.get("traceId").asString()).toUuid(),
                    receivedAt,
                    receivedAt,
                    "ERROR".equals(span.get("status").asString()),
                    List.of(new ImportantTraceCopy.RuleMatch(
                            UUID.fromString(item.get("ruleId").asString()),
                            item.get("ruleName").asString(),
                            expiresAt))));
        });
        TestRoles.asIngester();
        importantWriter.copyImportant(copies, now);
        refreshImportant();
        assertImportantSourceOrder();
        TestRoles.asQuery();
        drainOwnedWork(List.of(TRACE_A, TRACE_B, BRIDGE, TRACE_D), lateReceivedAt);
        seedAnalyticsWidgets();
        assertStorageRows();
    }

    private void drainOwnedWork(List<TraceId> ownedWork, Instant position) {
        assertThat(projection.tryLock(LOGIN)).isTrue();
        ArrayDeque<TraceId> pending = new ArrayDeque<>(ownedWork);
        int batches = 0;
        while (!pending.isEmpty()) {
            batches++;
            if (batches > ownedWork.size()) {
                throw new AssertionError("owned projection did not quiesce within its work bound");
            }
            TraceId traceId = pending.removeFirst();
            BusinessOperation operation = linker.link(loginDefinition, new WalkStart.FromTrace(traceId));
            assertThat(operation.truncated()).isFalse();
            projection.project(operation, traceId, now);
        }
        assertThat(pending).isEmpty();
        projection.saveCheckpoint(new ProjectionCheckpoint(
                LOGIN, DefinitionFingerprint.of(loginDefinition), position, ownedWork.getLast(), now));
    }

    private void seedInitialBatch() {
        writeBatch("initial", false);
        List<UUID> initialIds = traceIds("initial");
        assertThat(count("tc.span", initialIds)).isEqualTo(4);
        assertThat(count("tc.trace_attribute", initialIds)).isZero();
        writeBatch("initial", true);
        writeBatch("initial", true);
        TestRoles.asQuery();
        JsonNode storage = expected.get("storage");
        assertThat(count("tc.span", initialIds))
                .isEqualTo(storage.get("initialSpansAfterReplay").asInt());
        assertThat(count("tc.trace_attribute", initialIds))
                .isEqualTo(storage.get("initialAttributesAfterReplay").asInt());
        assertThat(countResources(initialResourceHashes()))
                .isEqualTo(storage.get("initialResourcesAfterReplay").asInt());
    }

    private void writeBatch(String batch, boolean searchable) {
        IngestBatchBuilder builder = aBatch().receivedAt("late".equals(batch) ? lateReceivedAt : receivedAt);
        if (searchable) {
            List<String> keys = new ArrayList<>();
            dataset.get("searchableKeys").forEach(key -> keys.add(key.asString()));
            builder.searchableKeys(keys.toArray(String[]::new));
        }
        dataset.get("resources")
                .forEach(resource -> builder.resource(
                        resource.get("service").asString(),
                        resource.get("attributesJson").asString(),
                        resource.get("schemaUrl").asString()));
        dataset.get("spans").forEach(node -> {
            if (batch.equals(node.get("batch").asString())) {
                builder.span(span(node), node.get("service").asString());
            }
        });
        TestRoles.asIngester();
        writer.write(builder.build());
        TestRoles.asQuery();
    }

    private void writeOverflow() {
        JsonNode overflow = dataset.get("overflow");
        Instant first = Instant.parse(overflow.get("firstStart").asString());
        IngestBatchBuilder builder = aBatch().receivedAt(receivedAt.plus(Duration.ofMinutes(1)))
                .searchableKeys(
                        overflow.get("criterionKey").asString(),
                        overflow.get("groupKey").asString());
        for (int index = 0; index < overflow.get("count").asInt(); index++) {
            String suffix = "%02d".formatted(index);
            Span span = aSpan().traceId(
                            TraceId.parse(overflow.get("traceIdPrefix").asString() + suffix))
                    .spanId(overflow.get("spanIdPrefix").asString() + suffix)
                    .name("golden-overflow-" + suffix)
                    .start(first.plusSeconds(index))
                    .attributes(AttributesBuilder.attributes()
                            .put(
                                    overflow.get("criterionKey").asString(),
                                    overflow.get("criterionValue").asString())
                            .put(
                                    overflow.get("groupKey").asString(),
                                    overflow.get("groupValueFormat").asString().formatted(index))
                            .build())
                    .build();
            builder.span(span, overflow.get("service").asString());
        }
        TestRoles.asIngester();
        writer.write(builder.build());
        TestRoles.asQuery();
    }

    private Span span(JsonNode node) {
        var builder = aSpan().traceId(TraceId.parse(node.get("traceId").asString()))
                .spanId(node.get("spanId").asString())
                .name(node.get("name").asString())
                .kind(SpanKind.valueOf(node.get("kind").asString()))
                .start(Instant.parse(node.get("start").asString()))
                .duration(Duration.ofNanos(node.get("durationNanos").asLong()))
                .attributes(attributes(node.get("attributes")));
        if (!node.get("parentSpanId").isNull()) {
            builder.parent(ru.aasmc.tracing.collector.domain.trace.SpanId.parse(
                    node.get("parentSpanId").asString()));
        }
        if ("ERROR".equals(node.get("status").asString())) {
            builder.error();
        }
        return builder.build();
    }

    private static Attributes attributes(JsonNode nodes) {
        AttributesBuilder builder = AttributesBuilder.attributes();
        nodes.forEach(node -> {
            String key = node.get("key").asString();
            JsonNode value = node.get("value");
            switch (node.get("type").asString()) {
                case "string" -> builder.put(key, value.asString());
                case "bool" -> builder.put(key, new AttributeValue.BoolValue(value.asBoolean()));
                case "int" -> builder.put(key, value.asLong());
                case "double" -> builder.put(key, new AttributeValue.DoubleValue(value.asDouble()));
                case "array" -> {
                    List<AttributeValue> values = new ArrayList<>();
                    value.forEach(item -> values.add(new AttributeValue.StringValue(item.asString())));
                    builder.put(key, new AttributeValue.ArrayValue(values));
                }
                default -> throw new IllegalArgumentException("unsupported fixture attribute type");
            }
        });
        return builder.build();
    }

    private void seedAnalyticsWidgets() {
        dataset.get("analyticsWidgets").forEach(node -> {
            List<KeyValue> criteria = new ArrayList<>();
            node.get("criteria")
                    .forEach(criterion -> criteria.add(new KeyValue(
                            criterion.get("key").asString(),
                            criterion.get("value").asString())));
            widgets.insert(new AnalyticsWidget(
                    UUID.fromString(node.get("id").asString()),
                    node.get("name").asString(),
                    AnalyticsMetricType.valueOf(node.get("metricType").asString()),
                    node.get("definitionName").isNull()
                            ? null
                            : node.get("definitionName").asString(),
                    node.get("groupByKey").isNull()
                            ? null
                            : node.get("groupByKey").asString(),
                    node.get("position").asInt(),
                    true,
                    1,
                    now,
                    now,
                    criteria));
        });
    }

    private void assertStorageRows() {
        List<UUID> allIds = allTraceIds();
        assertThat(count("tc.span", allIds)).isEqualTo(27);
        assertThat(count("tc.important_span", List.of(TRACE_A.toUuid(), TRACE_C.toUuid(), TRACE_D.toUuid())))
                .isEqualTo(4);
        JsonNode storage = expected.get("storage");
        assertThat(count("tc.span", allIds))
                .isEqualTo(storage.get("ordinarySpans").asInt());
        assertThat(count("tc.trace_attribute", List.of(TRACE_A.toUuid())))
                .isEqualTo(storage.get("traceAAttributesAfterReplay").asInt());
        assertThat(projection.findByTrace(TRACE_B)).singleElement().satisfies(operation -> {
            assertThat(operation.memberIds()).containsExactlyInAnyOrder(TRACE_A, TRACE_B, BRIDGE);
            assertThat(operation.startedAt()).isEqualTo(Instant.parse("2040-01-01T00:00:10.123456Z"));
            assertThat(operation.endedAt()).isEqualTo(Instant.parse("2040-01-01T00:00:21Z"));
        });
    }

    private void assertImportantSourceOrder() {
        try {
            String ordinaryIndex = IndexNames.bucket("tc-span-v1-", receivedAt).name();
            String ordinaryId = TRACE_A.toHex() + ":f000000000000001:" + receivedAt.toEpochMilli();
            JsonNode ordinary = openSearch
                    .get(get -> get.index(ordinaryIndex).id(ordinaryId).routing(TRACE_A.toHex()), JsonNode.class)
                    .source();
            JsonNode important = openSearch
                    .get(
                            get -> get.index("tc-important-span-v1")
                                    .id(TRACE_A.toHex() + ":f000000000000001")
                                    .routing(TRACE_A.toHex()),
                            JsonNode.class)
                    .source();
            assertThat(ordinary.get("attributes").toString())
                    .isEqualTo(OtlpJson.attributes(span(span("aRoot")).attributes()));
            assertThat(important.get("attributes").toString())
                    .as("ordinary=%s; important=%s", ordinary.get("attributes"), important.get("attributes"))
                    .isEqualTo(ordinary.get("attributes").toString());
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot compare ordinary and important source order", exception);
        }
    }

    private void refreshImportant() {
        try {
            openSearch.indices().refresh(refresh -> refresh.index("tc-important-*-v1"));
        } catch (IOException exception) {
            throw new IllegalStateException("OpenSearch important fixture refresh failed", exception);
        }
    }

    private void dropOrdinaryAfterProjection() {
        List<UUID> ids = new ArrayList<>();
        dataset.get("ordinaryExpiryAfterProjection")
                .forEach(item -> ids.add(
                        TraceId.parse(span(item.asString()).get("traceId").asString())
                                .toUuid()));
        TestRoles.clear();
        try {
            var response = openSearch.deleteByQuery(delete -> delete.index("tc-span-read-v1", "tc-attribute-read-v1")
                    .query(query -> query.terms(terms -> terms.field("trace_id")
                            .terms(values -> values.value(ids.stream()
                                    .map(TraceId::fromUuid)
                                    .map(TraceId::toHex)
                                    .map(FieldValue::of)
                                    .toList()))))
                    .conflicts(Conflicts.Abort)
                    .refresh(Refresh.True));
            if (!response.failures().isEmpty()) {
                throw new IllegalStateException("OpenSearch fixture delete failed");
            }
        } catch (IOException exception) {
            throw new IllegalStateException("OpenSearch fixture delete failed", exception);
        }
        TestRoles.asQuery();
    }

    private String typedCriteria() {
        return "attr.contract.criteria=alpha&attr.contract.criteria=beta&attr.contract.criteria=alpha"
                + "&attr.contract.type.string=text&attr.contract.type.bool=true"
                + "&attr.contract.type.int=9223372036854775807&attr.contract.type.double=3.5"
                + "&attr.contract.type.array=one&attr.contract.type.array=two&from=" + day + "&to=" + now;
    }

    private UUID operationId(String key, String value) {
        return projection
                .findByCorrelation(LOGIN, new KeyValue(key, value))
                .orElseThrow()
                .id();
    }

    private long count(String table, List<UUID> ids) {
        if (table.equals("tc.span") || table.equals("tc.trace_attribute") || table.equals("tc.important_span")) {
            String family = switch (table) {
                case "tc.span" -> "span";
                case "tc.trace_attribute" -> "attribute";
                default -> "important-span";
            };
            return openSearchCount(family, ids.stream().map(TraceId::fromUuid).toList());
        }
        if (table.equals("tc.operation_work_request")) {
            return openSearchWorkCount(ids);
        }
        throw new IllegalArgumentException("Unsupported OpenSearch fixture table: " + table);
    }

    private long openSearchWorkCount(List<UUID> ids) {
        try {
            var response = openSearch.search(
                    search -> search.index("tc-operation-work-v1")
                            .size(0)
                            .trackTotalHits(total -> total.enabled(true))
                            .query(query -> {
                                if (ids.isEmpty()) {
                                    return query.matchAll(all -> all);
                                }
                                return query.terms(terms -> terms.field("trace_id")
                                        .terms(values -> values.value(ids.stream()
                                                .map(TraceId::fromUuid)
                                                .map(TraceId::toHex)
                                                .map(FieldValue::of)
                                                .toList())));
                            }),
                    JsonNode.class);
            return response.hits().total().value();
        } catch (IOException exception) {
            throw new IllegalStateException("OpenSearch work fixture count failed", exception);
        }
    }

    private JsonNode workDocument(UUID traceId) {
        try {
            return openSearch
                    .get(
                            get -> get.index("tc-operation-work-v1")
                                    .id(TraceId.fromUuid(traceId).toHex())
                                    .realtime(true),
                            JsonNode.class)
                    .source();
        } catch (IOException exception) {
            throw new IllegalStateException("OpenSearch work fixture read failed", exception);
        }
    }

    private long openSearchCount(String family, List<TraceId> traceIds) {
        try {
            String index = family.startsWith("important-") ? "tc-" + family + "-v1" : "tc-" + family + "-read-v1";
            var response = openSearch.search(
                    search -> search.index(index)
                            .size(0)
                            .trackTotalHits(total -> total.enabled(true))
                            .query(query -> {
                                if (traceIds.isEmpty()) {
                                    return query.matchAll(all -> all);
                                }
                                return query.terms(terms -> terms.field("trace_id")
                                        .terms(values -> values.value(traceIds.stream()
                                                .map(TraceId::toHex)
                                                .map(FieldValue::of)
                                                .toList())));
                            }),
                    JsonNode.class);
            return response.hits().total().value();
        } catch (IOException exception) {
            throw new IllegalStateException("OpenSearch fixture count failed", exception);
        }
    }

    private long countResources(List<Long> hashes) {
        try {
            var response = openSearch.search(
                    search -> search.index("tc-resource-read-v1")
                            .size(0)
                            .trackTotalHits(total -> total.enabled(true))
                            .query(query -> query.terms(terms -> terms.field("resource_hash")
                                    .terms(values -> values.value(hashes.stream()
                                            .map(DocumentIds::resourceHash)
                                            .map(FieldValue::of)
                                            .toList())))),
                    JsonNode.class);
            return response.hits().total().value();
        } catch (IOException exception) {
            throw new IllegalStateException("OpenSearch resource count failed", exception);
        }
    }

    private static List<Long> initialResourceHashes() {
        return List.of(
                IngestBatchBuilder.resourceHashOf("contract-gateway", "https://opentelemetry.io/schemas/1.24.0"),
                IngestBatchBuilder.resourceHashOf("contract-auth", null),
                IngestBatchBuilder.resourceHashOf("contract-worker", null));
    }

    private List<UUID> traceIds(String batch) {
        List<UUID> ids = new ArrayList<>();
        dataset.get("spans").forEach(node -> {
            if (batch.equals(node.get("batch").asString())) {
                ids.add(TraceId.parse(node.get("traceId").asString()).toUuid());
            }
        });
        return ids.stream().distinct().toList();
    }

    private List<UUID> allTraceIds() {
        List<UUID> ids = new ArrayList<>();
        dataset.get("spans")
                .forEach(node ->
                        ids.add(TraceId.parse(node.get("traceId").asString()).toUuid()));
        JsonNode overflow = dataset.get("overflow");
        for (int index = 0; index < overflow.get("count").asInt(); index++) {
            ids.add(TraceId.parse(overflow.get("traceIdPrefix").asString() + "%02d".formatted(index))
                    .toUuid());
        }
        return ids.stream().distinct().toList();
    }

    private JsonNode span(String key) {
        for (JsonNode node : dataset.get("spans")) {
            if (key.equals(node.get("key").asString())) {
                return node;
            }
        }
        throw new IllegalArgumentException("unknown fixture span " + key);
    }

    private Map<String, String> resourceHashes() {
        Map<String, String> hashes = new LinkedHashMap<>();
        hashes.put(
                "gatewayResource",
                TestTraces.hashHex(IngestBatchBuilder.resourceHashOf(
                        "contract-gateway", "https://opentelemetry.io/schemas/1.24.0")));
        hashes.put("authResource", TestTraces.hashHex(IngestBatchBuilder.resourceHashOf("contract-auth", null)));
        return hashes;
    }

    private static String operationCursor(Instant startedAt, UUID id) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString((startedAt + ":" + id).getBytes(StandardCharsets.UTF_8));
    }

    private void assertAnalyticsContract(Map<String, String> dynamic) {
        JsonNode response = getJson("/api/v2/analytics?window=PT1H", HttpStatus.OK);
        List<String> fixtureIds = widgetIds().stream().map(UUID::toString).toList();
        List<JsonNode> selected = new ArrayList<>();
        response.get("results").forEach(result -> {
            if (fixtureIds.contains(result.get("id").asString())) {
                selected.add(result);
            }
        });
        ObjectNode filtered = (ObjectNode) response.deepCopy();
        filtered.set("results", mapper.valueToTree(selected));
        assertJson("analytics", filtered, dynamic);
    }

    private JsonNode selectContractKeys(JsonNode keys) {
        List<String> selected = new ArrayList<>();
        keys.forEach(key -> {
            if (key.asString().startsWith("contract.")) {
                selected.add(key.asString());
            }
        });
        return mapper.valueToTree(selected);
    }

    private static JsonNode selectById(JsonNode values, String id) {
        for (JsonNode value : values) {
            if (id.equals(value.get("id").asString())) {
                return value;
            }
        }
        throw new AssertionError("missing settings entry " + id);
    }

    private JsonNode getJson(String path, HttpStatus status) {
        ResponseEntity<String> response = exchange(path, HttpMethod.GET, issuer.reader(), null);
        assertThat(response.getStatusCode()).as(response.getBody()).isEqualTo(status);
        if (status == HttpStatus.NO_CONTENT) {
            return mapper.nullNode();
        }
        return mapper.readTree(response.getBody());
    }

    /** Отсутствующее тело означает запрос без JSON payload. */
    private ResponseEntity<String> exchange(String path, HttpMethod method, String token, @Nullable String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        if (body != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }

    private void assertResponse(
            String name, ResponseEntity<String> response, HttpStatus status, Map<String, String> replacements) {
        assertThat(response.getStatusCode()).as(response.getBody()).isEqualTo(status);
        if (status == HttpStatus.NO_CONTENT) {
            assertThat(response.getBody()).isNullOrEmpty();
            assertThat(expected.get(name).isNull()).isTrue();
            return;
        }
        assertJson(name, mapper.readTree(response.getBody()), replacements);
    }

    private void assertJson(String name, JsonNode actual, Map<String, String> replacements) {
        String json = expected.get(name).toString();
        for (Map.Entry<String, String> replacement : replacements.entrySet()) {
            json = json.replace("${" + replacement.getKey() + "}", replacement.getValue());
        }
        JsonNode wanted = mapper.readTree(json);
        assertThat(actual).as(name).isEqualTo(wanted);
    }

    private Instant instant(String name) {
        return Instant.parse(dataset.get("clock").get(name).asString());
    }

    private static JsonNode resource(ObjectMapper mapper, String name) {
        try (InputStream input = StorageContractIT.class.getResourceAsStream(ROOT + name)) {
            if (input == null) {
                throw new IllegalArgumentException("missing contract resource " + name);
            }
            return mapper.readTree(input);
        } catch (IOException exception) {
            throw new IllegalStateException("cannot read contract resource " + name, exception);
        }
    }

    private long countOperations(String definition) {
        try {
            return openSearch
                    .search(
                            search -> search.index("tc-operation-v1")
                                    .size(0)
                                    .trackTotalHits(total -> total.enabled(true))
                                    .query(query -> query.term(term ->
                                            term.field("definition_name").value(FieldValue.of(definition)))),
                            JsonNode.class)
                    .hits()
                    .total()
                    .value();
        } catch (IOException exception) {
            throw new IllegalStateException("OpenSearch operation count failed", exception);
        }
    }

    private void cleanUp() {
        TestRoles.clear();
        deleteOperationFixtures();
        deleteSettingsFixtures();
        importantWriter.deleteOrphanedResources(1000);
    }

    /** Удаляет work/projection/lease documents без SQL и останавливает конфликтующую fixture mutation. */
    private void deleteOperationFixtures() {
        try {
            for (String family : List.of("operation", "operation-work", "operation-checkpoint", "lease")) {
                var response = openSearch.deleteByQuery(delete -> delete.index("tc-" + family + "-v1")
                        .query(query -> query.matchAll(all -> all))
                        .conflicts(Conflicts.Abort)
                        .refresh(Refresh.True));
                if (!response.failures().isEmpty() || response.versionConflicts() > 0) {
                    throw new IllegalStateException("OpenSearch operation fixture cleanup failed");
                }
            }
        } catch (IOException exception) {
            throw new IllegalStateException("OpenSearch operation fixture cleanup failed", exception);
        }
    }

    /** Удаляет OpenSearch settings и между фазами golden isolation test, не только через общий extension. */
    private void deleteSettingsFixtures() {
        try {
            var response = openSearch.deleteByQuery(delete -> delete.index("tc-settings-v1")
                    .query(query -> query.matchAll(all -> all))
                    .conflicts(Conflicts.Abort)
                    .refresh(Refresh.True));
            if (!response.failures().isEmpty() || response.versionConflicts() > 0) {
                throw new IllegalStateException("OpenSearch settings fixture cleanup failed");
            }
        } catch (IOException exception) {
            throw new IllegalStateException("OpenSearch settings fixture cleanup failed", exception);
        }
    }

    private List<UUID> widgetIds() {
        List<UUID> ids = new ArrayList<>();
        dataset.get("analyticsWidgets")
                .forEach(widget -> ids.add(UUID.fromString(widget.get("id").asString())));
        return ids;
    }
}
