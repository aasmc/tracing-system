package ru.aasmc.tracing.collector.opensearch.spike;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.apache.hc.core5.http.HttpHost;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.json.jackson3.JacksonJsonpMapper;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.HealthStatus;
import org.opensearch.client.opensearch._types.OpenSearchException;
import org.opensearch.client.opensearch._types.Refresh;
import org.opensearch.client.opensearch._types.ShardStatistics;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.mapping.DynamicMapping;
import org.opensearch.client.opensearch.cluster.HealthResponse;
import org.opensearch.client.opensearch.core.BulkResponse;
import org.opensearch.client.opensearch.core.CreatePitResponse;
import org.opensearch.client.opensearch.core.DeletePitResponse;
import org.opensearch.client.opensearch.core.GetResponse;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.bulk.BulkOperation;
import org.opensearch.client.opensearch.core.bulk.BulkResponseItem;
import org.opensearch.client.opensearch.core.search.Hit;
import org.opensearch.client.opensearch.core.search.Pit;
import org.opensearch.client.opensearch.core.search.TotalHitsRelation;
import org.opensearch.client.opensearch.generic.Body;
import org.opensearch.client.opensearch.generic.Request;
import org.opensearch.client.opensearch.generic.Requests;
import org.opensearch.client.opensearch.generic.Response;
import org.opensearch.client.opensearch.indices.TranslogDurability;
import org.opensearch.client.transport.OpenSearchTransport;
import org.opensearch.client.transport.httpclient5.ApacheHttpClient5Transport;
import org.opensearch.client.transport.httpclient5.ApacheHttpClient5TransportBuilder;
import org.opensearch.client.transport.httpclient5.ResponseException;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class OpenSearchCompatibilityIT {

    static final String IMAGE = "opensearchproject/opensearch:3.10.1";
    private static final ObjectMapper JSON3 = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final String SPIKE_LABEL = "ru.aasmc.tracing.opensearch-spike";
    private static final String SPIKE_VALUE = "os-0-2";

    private static GenericContainer<?> sharedContainer;
    private static OpenSearchTransport sharedTransport;
    private static OpenSearchClient sharedClient;

    private final List<String> indices = new ArrayList<>();

    @BeforeAll
    static synchronized void startSharedCluster() {
        if (sharedClient != null) {
            return;
        }
        sharedContainer = openSearchContainer("tcs-os02-single")
                .withEnv("discovery.type", "single-node")
                .withExposedPorts(9200);
        sharedContainer.start();
        sharedTransport = transport(sharedContainer);
        sharedClient = new OpenSearchClient(sharedTransport);
        Runtime.getRuntime().addShutdownHook(new Thread(OpenSearchCompatibilityIT::closeSharedCluster));
    }

    @AfterEach
    void deleteTestIndices() throws IOException {
        if (!indices.isEmpty()) {
            sharedClient.indices().delete(d -> d.index(indices).ignoreUnavailable(true));
            indices.clear();
        }
    }

    @Test
    @DisplayName("Java 25 выбирает Jackson 3 класс из multi-release JAR точных версий")
    void given_java25AndMultiReleaseClient_when_infoQueried_then_versionedJackson3ClassAndTransportSelected()
            throws IOException {
        assertThat(System.getProperty("java.specification.version")).isEqualTo("25");
        assertThat(sharedTransport).isInstanceOf(ApacheHttpClient5Transport.class);
        assertThat(sharedTransport.jsonpMapper()).isInstanceOf(JacksonJsonpMapper.class);
        assertThat(((JacksonJsonpMapper) sharedTransport.jsonpMapper()).objectMapper())
                .isSameAs(JSON3);
        assertThat(JSON3.isEnabled(DeserializationFeature.FAIL_ON_TRAILING_TOKENS))
                .isFalse();
        assertThat(JacksonJsonpMapper.class
                        .getResource("JacksonJsonpMapper.class")
                        .toExternalForm())
                .contains("/META-INF/versions/21/org/opensearch/client/json/jackson3/JacksonJsonpMapper.class");
        assertThat(sharedClient.info().version().number()).isEqualTo("3.10.1");
        assertThat(sharedClient.info().version().distribution()).isEqualTo("opensearch");
        assertThat(JSON3.readTree("{\"generation\":3}").get("generation").intValue())
                .isEqualTo(3);
    }

    @Test
    @DisplayName("Детерминированный create требует сверки GET, а CAS и routing отклоняют неверные записи")
    void given_deterministicDocument_when_duplicateAndCasExecuted_then_getVerifiesContentAndStaleWritesFail()
            throws IOException {
        String index = newIndex("spike-crud");
        createCrudIndex(index, 2);
        String id = "f0000000000000000000000000000001:1111111111111111:1767225600000";
        String routing = "f0000000000000000000000000000001";
        String wrongRouting = differentRouting(index, routing);
        ObjectNode original = JSON3.createObjectNode()
                .put("trace_id", routing)
                .put("content_hash", "hash-v1")
                .put("state", "created");
        original.putObject("payload").put("value", "original");

        assertThat(sharedClient
                        .create(c -> c.index(index)
                                .id(id)
                                .routing(routing)
                                .document(original)
                                .refresh(Refresh.True))
                        .result()
                        .jsonValue())
                .isEqualTo("created");
        assertConflict(() ->
                sharedClient.create(c -> c.index(index).id(id).routing(routing).document(original)));
        ObjectNode conflicting = original.deepCopy();
        conflicting.put("content_hash", "hash-v2").put("state", "overwrite");
        assertConflict(() ->
                sharedClient.create(c -> c.index(index).id(id).routing(routing).document(conflicting)));

        GetResponse<JsonNode> wrongRoute = sharedClient.get(
                g -> g.index(index).id(id).routing(wrongRouting).realtime(true), JsonNode.class);
        assertThat(wrongRoute.found()).isFalse();
        GetResponse<JsonNode> get = realtimeGet(index, id, routing);
        assertThat(get.found()).isTrue();
        assertThat(get.source()).isEqualTo(original);
        assertThat(get.seqNo()).isNotNull();
        assertThat(get.primaryTerm()).isNotNull();

        SearchResponse<JsonNode> routed = strictSearch(
                sharedClient.search(
                        s -> s.index(index).routing(routing).query(q -> q.matchAll(m -> m)), JsonNode.class),
                1);
        assertThat(routed.hits().hits().getFirst().id()).isEqualTo(id);
        strictSearch(
                sharedClient.search(
                        s -> s.index(index).routing(wrongRouting).query(q -> q.matchAll(m -> m)), JsonNode.class),
                0);

        sharedClient.update(
                u -> u.index(index)
                        .id(id)
                        .routing(routing)
                        .ifSeqNo(get.seqNo())
                        .ifPrimaryTerm(get.primaryTerm())
                        .doc(Map.of("state", "updated"))
                        .refresh(Refresh.True),
                JsonNode.class);
        assertConflict(() -> sharedClient.update(
                u -> u.index(index)
                        .id(id)
                        .routing(routing)
                        .ifSeqNo(get.seqNo())
                        .ifPrimaryTerm(get.primaryTerm())
                        .doc(Map.of("state", "stale")),
                JsonNode.class));
        GetResponse<JsonNode> updated = realtimeGet(index, id, routing);
        assertThat(updated.source().get("state").stringValue()).isEqualTo("updated");
        assertThat(updated.source().get("content_hash").stringValue()).isEqualTo("hash-v1");

        assertConflict(() -> sharedClient.delete(
                d -> d.index(index).id(id).routing(routing).ifSeqNo(get.seqNo()).ifPrimaryTerm(get.primaryTerm())));
        assertThat(sharedClient
                        .delete(d -> d.index(index)
                                .id(id)
                                .routing(routing)
                                .ifSeqNo(updated.seqNo())
                                .ifPrimaryTerm(updated.primaryTerm())
                                .refresh(Refresh.True))
                        .result()
                        .jsonValue())
                .isEqualTo("deleted");
        assertThat(realtimeGet(index, id, routing).found()).isFalse();
    }

    @Test
    @DisplayName("HTTP 200 от Bulk не засчитывается без проверки ошибки каждого элемента")
    void given_independentBulkItems_when_oneMappingFails_then_httpSuccessContainsIndependentItemError()
            throws IOException {
        String index = newIndex("spike-bulk-errors");
        createCrudIndex(index);
        ObjectNode valid = JSON3.createObjectNode().put("trace_id", "trace-a").put("content_hash", "hash-a");
        ObjectNode invalid = JSON3.createObjectNode().put("trace_id", "trace-b").put("unknown_root", "forbidden");
        List<BulkOperation> operations = List.of(
                BulkOperation.of(b -> b.create(c -> c.index(index).id("valid").document(valid))),
                BulkOperation.of(b -> b.index(i -> i.index(index).id("invalid").document(invalid))));

        BulkResponse response = sharedClient.bulk(b -> b.operations(operations).refresh(Refresh.WaitFor));

        assertThat(response.errors()).isTrue();
        assertThat(response.items()).hasSize(2);
        int inspected = 0;
        for (BulkResponseItem item : response.items()) {
            inspected++;
            if (item.id().equals("valid")) {
                assertThat(item.status()).isEqualTo(201);
                assertThat(item.error()).isNull();
                assertSuccessfulShards(item.shards(), 1);
            } else {
                assertThat(item.id()).isEqualTo("invalid");
                assertThat(item.status()).isEqualTo(400);
                assertThat(item.error()).isNotNull();
                assertThat(item.error().type()).isEqualTo("strict_dynamic_mapping_exception");
            }
        }
        assertThat(inspected).isEqualTo(2);
        assertThat(realtimeGet(index, "valid", null).found()).isTrue();
        assertThat(realtimeGet(index, "invalid", null).found()).isFalse();
    }

    @Test
    @DisplayName("Реальный NDJSON в границах пять-пятнадцать мегабайт записывается без скрытых ошибок")
    void given_thousandLargeDocuments_when_ndjsonBulkExecuted_then_everyItemAndExactTotalAreChecked()
            throws IOException {
        String index = newIndex("spike-bulk-size");
        createCrudIndex(index);
        int operationCount = 1_000;
        ByteArrayOutputStream ndjson = new ByteArrayOutputStream(13_000_000);
        for (int i = 0; i < operationCount; i++) {
            String id = "large-%04d".formatted(i);
            String action =
                    "{\"index\":{\"_index\":\"" + index + "\",\"_id\":\"" + id + "\",\"routing\":\"trace-a\"}}\n";
            ndjson.writeBytes(action.getBytes(StandardCharsets.UTF_8));
            ObjectNode document =
                    JSON3.createObjectNode().put("trace_id", "trace-a").put("content_hash", "hash-%04d".formatted(i));
            document.putObject("payload").put("blob", "%04d".formatted(i) + "x".repeat(12 * 1024));
            ndjson.writeBytes(JSON3.writeValueAsBytes(document));
            ndjson.writeBytes("\n".getBytes(StandardCharsets.UTF_8));
        }
        byte[] payload = ndjson.toByteArray();
        assertThat(payload.length).isBetween(5_000_000, 15_000_000);

        try (Body requestBody = Body.from(payload, "application/x-ndjson")) {
            Request request = Requests.builder()
                    .method("POST")
                    .endpoint("/_bulk")
                    .query(Map.of("refresh", "wait_for", "timeout", "60s"))
                    .body(requestBody)
                    .build();
            try (Response response = sharedClient.generic().execute(request);
                    Body responseBody = response.getBody().orElseThrow()) {
                tools.jackson.databind.JsonNode bulk = JSON3.readTree(responseBody.bodyAsString());
                assertThat(response.getStatus()).isEqualTo(200);
                assertThat(bulk.get("errors").booleanValue()).isFalse();
                assertThat(bulk.get("items").size()).isEqualTo(operationCount);
                int inspected = 0;
                for (tools.jackson.databind.JsonNode item : bulk.get("items")) {
                    tools.jackson.databind.JsonNode indexed = item.get("index");
                    assertThat(indexed.get("status").intValue()).isEqualTo(201);
                    assertThat(indexed.get("result").stringValue()).isEqualTo("created");
                    assertThat(indexed.has("error")).isFalse();
                    assertThat(indexed.at("/_shards/total").intValue()).isEqualTo(1);
                    assertThat(indexed.at("/_shards/successful").intValue()).isEqualTo(1);
                    assertThat(indexed.at("/_shards/failed").intValue()).isZero();
                    inspected++;
                }
                assertThat(inspected).isEqualTo(operationCount);
            }
        }
        strictSearch(
                sharedClient.search(s -> s.index(index).size(0).trackTotalHits(t -> t.enabled(true)), JsonNode.class),
                operationCount);
    }

    @Test
    @DisplayName("Два data-узла подтверждают primary и replica при ожидании двух активных shard")
    void given_twoDataNodes_when_waitForTwoActiveShards_then_primaryReplicaAndRequestTranslogAreActive()
            throws IOException {
        try (Network network = Network.newNetwork();
                GenericContainer<?> node1 = clusterNode("node1", network);
                GenericContainer<?> node2 = clusterNode("node2", network)) {
            node1.start();
            node2.start();
            try (OpenSearchTransport transport = transport(node1)) {
                OpenSearchClient client = new OpenSearchClient(transport);
                HealthResponse nodes = client.cluster()
                        .health(h -> h.waitForNodes(w -> w.count(2)).timeout(t -> t.time("60s")));
                assertThat(nodes.timedOut()).isFalse();
                assertThat(nodes.numberOfNodes()).isEqualTo(2);
                assertThat(nodes.numberOfDataNodes()).isEqualTo(2);

                String index = "spike-two-data-nodes";
                client.indices()
                        .create(c -> c.index(index)
                                .waitForActiveShards(w -> w.count(2))
                                .settings(s -> s.numberOfShards(1)
                                        .numberOfReplicas(1)
                                        .translogDurability(TranslogDurability.Request))
                                .mappings(m -> m.dynamic(DynamicMapping.Strict)
                                        .properties("trace_id", p -> p.keyword(k -> k))
                                        .properties("content_hash", p -> p.keyword(k -> k))));
                HealthResponse green = client.cluster()
                        .health(h ->
                                h.index(index).waitForStatus(HealthStatus.Green).timeout(t -> t.time("60s")));
                assertThat(green.timedOut()).isFalse();
                assertThat(green.status()).isEqualTo(HealthStatus.Green);
                assertThat(green.numberOfDataNodes()).isEqualTo(2);
                assertThat(green.activePrimaryShards()).isEqualTo(1);
                assertThat(green.activeShards()).isEqualTo(2);
                assertThat(green.unassignedShards()).isZero();
                assertThat(client.indices()
                                .get(g -> g.index(index))
                                .get(index)
                                .settings()
                                .index()
                                .translog()
                                .durability())
                        .isEqualTo(TranslogDurability.Request);

                List<BulkOperation> writes = new ArrayList<>();
                for (int i = 0; i < 2; i++) {
                    ObjectNode document = JSON3.createObjectNode()
                            .put("trace_id", "trace-" + i)
                            .put("content_hash", "hash-" + i);
                    String id = "doc-" + i;
                    writes.add(BulkOperation.of(
                            b -> b.create(c -> c.index(index).id(id).document(document))));
                }
                BulkResponse response = client.bulk(b -> b.operations(writes)
                        .waitForActiveShards(w -> w.count(2))
                        .refresh(Refresh.WaitFor));
                assertThat(response.errors()).isFalse();
                assertThat(response.items()).hasSize(2);
                for (BulkResponseItem item : response.items()) {
                    assertThat(item.status()).isEqualTo(201);
                    assertThat(item.error()).isNull();
                    assertSuccessfulShards(item.shards(), 2);
                }
            }
        }
    }

    @Test
    @DisplayName("PIT на двух alias сохраняет полные страницы и гарантированно удаляется")
    void given_multipleAliasesAndPit_when_searchAfterPagesRead_then_exactTotalsAndNoPitLeak() throws IOException {
        String indexA = newIndex("spike-pit-a");
        String indexB = newIndex("spike-pit-b");
        String aliasA = "spike-pit-alias-a";
        String aliasB = "spike-pit-alias-b";
        createPitIndex(indexA, aliasA);
        createPitIndex(indexB, aliasB);
        bulkPitDocuments(
                indexA,
                List.of(
                        "f00000000000000000000000000000006",
                        "80000000000000000000000000000004",
                        "00000000000000000000000000000002"));
        bulkPitDocuments(
                indexB,
                List.of(
                        "e00000000000000000000000000000005",
                        "70000000000000000000000000000003",
                        "00000000000000000000000000000001"));
        CreatePitResponse pit = createPit(aliasA, aliasB);
        assertThat(pit.shards().total()).isEqualTo(2);
        assertCompleteShards(pit.shards());
        String pitId = pit.pitId();
        try {
            List<String> actual = new ArrayList<>();
            List<FieldValue> after = null;
            int nonEmptyPages = 0;
            while (true) {
                SearchResponse<JsonNode> response =
                        strictSearch(sharedClient.search(pitSearch(pitId, 2, after), JsonNode.class), 6);
                for (Hit<JsonNode> hit : response.hits().hits()) {
                    actual.add(hit.source().get("trace_id").stringValue());
                }
                if (response.hits().hits().isEmpty()) {
                    break;
                }
                nonEmptyPages++;
                after = response.hits().hits().getLast().sort();
            }
            assertThat(nonEmptyPages).isEqualTo(3);
            assertThat(actual)
                    .containsExactly(
                            "f00000000000000000000000000000006",
                            "e00000000000000000000000000000005",
                            "80000000000000000000000000000004",
                            "70000000000000000000000000000003",
                            "00000000000000000000000000000002",
                            "00000000000000000000000000000001")
                    .doesNotHaveDuplicates();
        } finally {
            deletePitAndVerify(pitId);
        }
    }

    @Test
    @DisplayName("Удаление индекса между страницами PIT не превращается в успешный частичный ответ")
    void given_pitAcrossAliases_when_indexDisappearsBetweenPages_then_partialResponseRejectedAndPitDeleted()
            throws IOException {
        String indexA = newIndex("spike-pit-failure-a");
        String indexB = newIndex("spike-pit-failure-b");
        String aliasA = "spike-pit-failure-alias-a";
        String aliasB = "spike-pit-failure-alias-b";
        createPitIndex(indexA, aliasA);
        createPitIndex(indexB, aliasB);
        bulkPitDocuments(indexA, List.of("f00000000000000000000000000000001", "00000000000000000000000000000003"));
        bulkPitDocuments(indexB, List.of("e00000000000000000000000000000002", "00000000000000000000000000000004"));
        CreatePitResponse pit = createPit(aliasA, aliasB);
        String pitId = pit.pitId();
        try {
            SearchResponse<JsonNode> first =
                    strictSearch(sharedClient.search(pitSearch(pitId, 1, null), JsonNode.class), 4);
            assertThat(first.hits().hits()).hasSize(1);
            List<FieldValue> after = first.hits().hits().getFirst().sort();

            sharedClient.indices().delete(d -> d.index(indexB));
            assertThatThrownBy(() -> strictSearch(sharedClient.search(pitSearch(pitId, 1, after), JsonNode.class), 4))
                    .isInstanceOfAny(OpenSearchException.class, IllegalStateException.class);
            assertThatThrownBy(() -> createPit(aliasA, aliasB)).isInstanceOf(OpenSearchException.class);
        } finally {
            deletePitAndVerify(pitId);
        }
    }

    @Test
    @DisplayName("Строгий корень и неиндексируемый JSON сохраняют исходный source и доменные типы")
    void given_arbitraryDomainJson_when_roundTripped_then_rawSourceAndSemanticValuesAreFidelityChecked()
            throws IOException {
        String index = newIndex("spike-source-fidelity");
        sharedClient
                .indices()
                .create(c -> c.index(index)
                        .settings(s -> s.numberOfShards(1).numberOfReplicas(0))
                        .mappings(m -> m.dynamic(DynamicMapping.Strict)
                                .source(s -> s.enabled(true))
                                .properties("trace_id", p -> p.keyword(k -> k))
                                .properties("start_time", p -> p.dateNanos(d -> d))
                                .properties("end_time", p -> p.dateNanos(d -> d))
                                .properties("attributes", p -> p.object(o -> o.dynamic(DynamicMapping.False)))
                                .properties("events", p -> p.object(o -> o.dynamic(DynamicMapping.False)))
                                .properties("links", p -> p.object(o -> o.dynamic(DynamicMapping.False)))
                                .properties("scope_attributes", p -> p.object(o -> o.dynamic(DynamicMapping.False)))));
        String raw = """
                {
                  "trace_id": "f0000000000000000000000000000001",
                  "start_time": "2026-01-01T00:00:00.123456789Z",
                  "end_time": "2026-01-01T00:00:00.223456789Z",
                  "attributes": {
                    "intMin": -9223372036854775808,
                    "intMax": 9223372036854775807,
                    "doubleMax": 1.7976931348623157e308,
                    "doubleMin": 4.9e-324,
                    "negativeZero": -0.0,
                    "notANumber": "NaN",
                    "positiveInfinity": "Infinity",
                    "negativeInfinity": "-Infinity",
                    "bytes": {"$bytes": "AAEC/f7/"},
                    "kvlist": {"$kvlist": {"nested": [1, 1, true, null], "$bytes": "literal"}},
                    "first": "first",
                    "second": "second",
                    "arbitrary.user.key": {"deep": "not indexed"}
                  },
                  "events": [{"time": "2026-01-01T00:00:00.123456789Z", "user.field": 1}],
                  "links": [{"traceId": "e0000000000000000000000000000002"}],
                  "scope_attributes": {"scope.user": "raw"}
                }
                """;
        Request indexRequest = Requests.builder()
                .method("PUT")
                .endpoint("/" + index + "/_doc/fidelity")
                .query(Map.of("routing", "f0000000000000000000000000000001", "refresh", "wait_for"))
                .json(raw)
                .build();
        try (Response response = sharedClient.generic().execute(indexRequest);
                Body body = response.getBody().orElseThrow()) {
            String responseBody = body.bodyAsString();
            assertThat(response.getStatus()).as(responseBody).isEqualTo(201);
        }

        Request sourceRequest = Requests.builder()
                .method("GET")
                .endpoint("/" + index + "/_source/fidelity")
                .query(Map.of("routing", "f0000000000000000000000000000001", "realtime", "true"))
                .build();
        try (Response response = sharedClient.generic().execute(sourceRequest);
                Body body = response.getBody().orElseThrow()) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(body.bodyAsString()).isEqualTo(raw);
        }

        tools.jackson.databind.JsonNode expected = JSON3.readTree(raw);
        JsonNode fetched = realtimeGet(index, "fidelity", "f0000000000000000000000000000001")
                .source();
        assertThat(JSON3.readTree(fetched.toString())).isEqualTo(expected);
        assertThat(fetched.at("/attributes/intMin").longValue()).isEqualTo(Long.MIN_VALUE);
        assertThat(fetched.at("/attributes/intMax").longValue()).isEqualTo(Long.MAX_VALUE);
        assertThat(fetched.at("/attributes/doubleMax").doubleValue()).isEqualTo(Double.MAX_VALUE);
        assertThat(fetched.at("/attributes/doubleMin").doubleValue()).isEqualTo(Double.MIN_VALUE);
        assertThat(Double.doubleToRawLongBits(
                        fetched.at("/attributes/negativeZero").doubleValue()))
                .isEqualTo(Double.doubleToRawLongBits(-0.0d));
        assertThat(fetched.at("/attributes/notANumber").stringValue()).isEqualTo("NaN");
        assertThat(fetched.at("/attributes/positiveInfinity").stringValue()).isEqualTo("Infinity");
        assertThat(fetched.at("/attributes/negativeInfinity").stringValue()).isEqualTo("-Infinity");
        assertThat(Base64.getDecoder()
                        .decode(fetched.at("/attributes/bytes/$bytes").stringValue()))
                .containsExactly(0, 1, 2, (byte) 253, (byte) 254, (byte) 255);
        assertThat(fetched.at("/attributes/kvlist/$kvlist/$bytes").stringValue())
                .isEqualTo("literal");
        assertThat(fetched.at("/attributes/kvlist/$kvlist/nested/0").intValue()).isEqualTo(1);
        assertThat(fetched.at("/attributes/kvlist/$kvlist/nested/1").intValue()).isEqualTo(1);
        assertThat(fetched.at("/attributes/second").stringValue()).isEqualTo("second");

        var mapping = sharedClient
                .indices()
                .getMapping(m -> m.index(index))
                .get(index)
                .mappings();
        assertThat(mapping.dynamic()).isEqualTo(DynamicMapping.Strict);
        assertThat(mapping.source() == null
                        || !Boolean.FALSE.equals(mapping.source().enabled()))
                .isTrue();
        assertThat(mapping.properties().get("attributes").object().dynamic()).isEqualTo(DynamicMapping.False);
        assertThat(mapping.properties().get("attributes").object().properties()).isEmpty();
        strictSearch(
                sharedClient.search(
                        s -> s.index(index).query(q -> q.exists(e -> e.field("attributes.arbitrary.user.key.deep"))),
                        JsonNode.class),
                0);
        ObjectNode invalid = JSON3.createObjectNode().put("trace_id", "invalid").put("unknown_root", 1);
        assertThatThrownBy(() ->
                        sharedClient.create(c -> c.index(index).id("invalid").document(invalid)))
                .isInstanceOfSatisfying(
                        OpenSearchException.class, e -> assertThat(e.status()).isEqualTo(400));
    }

    @Test
    @DisplayName("date_nanos и keyword сохраняют наносекунды и беззнаковый порядок hex на границе long")
    void given_nanosecondsAndSignedLongBoundaries_when_sorted_then_exactLexicographicAndNanoOrder() throws IOException {
        String index = newIndex("spike-order");
        sharedClient
                .indices()
                .create(c -> c.index(index)
                        .settings(s -> s.numberOfShards(1).numberOfReplicas(0))
                        .mappings(m -> m.dynamic(DynamicMapping.Strict)
                                .properties("trace_id", p -> p.keyword(k -> k))
                                .properties("resource_hash", p -> p.keyword(k -> k))
                                .properties("start_time", p -> p.dateNanos(d -> d))
                                .properties("end_time", p -> p.dateNanos(d -> d))));
        List<String> hashes = List.of("0000000000000000", "7fffffffffffffff", "8000000000000000", "ffffffffffffffff");
        List<String> traces = List.of(
                "00000000000000000000000000000000",
                "7fffffffffffffffffffffffffffffff",
                "80000000000000000000000000000000",
                "ffffffffffffffffffffffffffffffff");
        List<String> nanos = List.of(
                "2026-01-01T00:00:00.123456789Z",
                "2026-01-01T00:00:00.123456788Z",
                "2026-01-01T00:00:00.123456787Z",
                "2026-01-01T00:00:00.123456786Z");
        List<BulkOperation> operations = new ArrayList<>();
        for (int i = 0; i < traces.size(); i++) {
            ObjectNode document = JSON3.createObjectNode()
                    .put("trace_id", traces.get(i))
                    .put("resource_hash", hashes.get(i))
                    .put("start_time", "2026-01-01T00:00:00.000000001Z")
                    .put("end_time", nanos.get(i));
            String id = "doc-" + i;
            operations.add(
                    BulkOperation.of(b -> b.create(c -> c.index(index).id(id).document(document))));
        }
        BulkResponse response = sharedClient.bulk(b -> b.operations(operations).refresh(Refresh.WaitFor));
        assertThat(response.errors()).isFalse();
        response.items().forEach(item -> assertThat(item.error()).isNull());

        assertThat(sortedValues(index, "trace_id", SortOrder.Asc)).containsExactlyElementsOf(traces);
        assertThat(sortedValues(index, "trace_id", SortOrder.Desc)).containsExactlyElementsOf(traces.reversed());
        assertThat(sortedValues(index, "resource_hash", SortOrder.Asc, "resource_hash"))
                .containsExactlyElementsOf(hashes);
        List<String> nanoOrder = sortedValues(index, "end_time", SortOrder.Asc);
        assertThat(nanoOrder).containsExactly(traces.get(3), traces.get(2), traces.get(1), traces.get(0));
        for (Hit<JsonNode> hit : strictSearch(
                        sharedClient.search(
                                s -> s.index(index).sort(so -> so.field(f -> f.field("end_time"))), JsonNode.class),
                        4)
                .hits()
                .hits()) {
            assertThat(hit.source().get("start_time").stringValue()).endsWith(".000000001Z");
            assertThat(hit.source().get("end_time").stringValue()).contains(".12345678");
        }
    }

    static OpenSearchClient client() {
        return sharedClient;
    }

    static String httpUri() {
        return "http://" + sharedContainer.getHost() + ":" + sharedContainer.getMappedPort(9200);
    }

    static <T> SearchResponse<T> strictSearch(SearchResponse<T> response, long expectedTotal) {
        assertThat(response.timedOut()).isFalse();
        assertThat(response.terminatedEarly()).isNotEqualTo(true);
        assertCompleteShards(response.shards());
        assertThat(response.hits().total()).isNotNull();
        assertThat(response.hits().total().relation()).isEqualTo(TotalHitsRelation.Eq);
        assertThat(response.hits().total().value()).isEqualTo(expectedTotal);
        return response;
    }

    static void assertCompleteShards(ShardStatistics shards) {
        assertThat(shards.failed()).isZero();
        int skipped = shards.skipped() == null ? 0 : shards.skipped();
        assertThat(shards.successful() + skipped).isEqualTo(shards.total());
    }

    static CreatePitResponse createPit(String... aliases) throws IOException {
        CreatePitResponse response = sharedClient.createPit(
                p -> p.index(List.of(aliases)).keepAlive(t -> t.time("1m")).allowPartialPitCreation(false));
        assertCompleteShards(response.shards());
        return response;
    }

    static void deletePitAndVerify(String pitId) throws IOException {
        DeletePitResponse deleted = sharedClient.deletePit(d -> d.pitId(pitId));
        assertThat(deleted.pits()).singleElement().satisfies(p -> {
            assertThat(p.pitId()).isEqualTo(pitId);
            assertThat(p.successful()).isTrue();
        });
        assertThat(sharedClient.getAllPits().pits()).noneMatch(p -> p.pitId().equals(pitId));
    }

    private static GenericContainer<?> openSearchContainer(String nodeName) {
        return new GenericContainer<>(DockerImageName.parse(IMAGE))
                .withLabel(SPIKE_LABEL, SPIKE_VALUE)
                .withEnv("node.name", nodeName)
                .withEnv("cluster.name", "tcs-os02-" + nodeName)
                .withEnv("DISABLE_SECURITY_PLUGIN", "true")
                .withEnv("DISABLE_INSTALL_DEMO_CONFIG", "true")
                .withEnv("OPENSEARCH_JAVA_OPTS", "-Xms512m -Xmx512m")
                .waitingFor(Wait.forHttp("/").forStatusCode(200).withStartupTimeout(Duration.ofMinutes(2)));
    }

    private static GenericContainer<?> clusterNode(String nodeName, Network network) {
        return openSearchContainer(nodeName)
                .withNetwork(network)
                .withNetworkAliases(nodeName)
                .withExposedPorts(9200)
                .withEnv("cluster.name", "tcs-os02-two-data")
                .withEnv("discovery.seed_hosts", "node1")
                .withEnv("cluster.initial_cluster_manager_nodes", "node1")
                .withEnv("node.roles", "cluster_manager,data,ingest");
    }

    private static OpenSearchTransport transport(GenericContainer<?> container) {
        HttpHost host = new HttpHost("http", container.getHost(), container.getMappedPort(9200));
        return ApacheHttpClient5TransportBuilder.builder(host)
                .setMapper(new JacksonJsonpMapper(JSON3))
                .setRequestConfigCallback(r -> r.setResponseTimeout(org.apache.hc.core5.util.Timeout.ofSeconds(60)))
                .build();
    }

    private static synchronized void closeSharedCluster() {
        if (sharedClient == null) {
            return;
        }
        OpenSearchTransport transport = sharedTransport;
        try (transport) {
            sharedClient = null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            sharedContainer.close();
        }
    }

    private String newIndex(String name) {
        indices.add(name);
        return name;
    }

    private static void createCrudIndex(String index) throws IOException {
        createCrudIndex(index, 1);
    }

    private static void createCrudIndex(String index, int shards) throws IOException {
        sharedClient
                .indices()
                .create(c -> c.index(index)
                        .settings(s -> s.numberOfShards(shards).numberOfReplicas(0))
                        .mappings(m -> m.dynamic(DynamicMapping.Strict)
                                .properties("trace_id", p -> p.keyword(k -> k))
                                .properties("content_hash", p -> p.keyword(k -> k))
                                .properties("state", p -> p.keyword(k -> k))
                                .properties("payload", p -> p.object(o -> o.dynamic(DynamicMapping.False)))));
    }

    private static String differentRouting(String index, String routing) throws IOException {
        int expectedShard = shardForRouting(index, routing);
        for (int i = 0; i < 64; i++) {
            String candidate = "%032x".formatted(i);
            if (shardForRouting(index, candidate) != expectedShard) {
                return candidate;
            }
        }
        throw new IllegalStateException("No routing value maps to a different shard");
    }

    private static int shardForRouting(String index, String routing) throws IOException {
        Request request = Requests.builder()
                .method("GET")
                .endpoint("/" + index + "/_search_shards")
                .query(Map.of("routing", routing))
                .build();
        try (Response response = sharedClient.generic().execute(request);
                Body body = response.getBody().orElseThrow()) {
            String responseBody = body.bodyAsString();
            assertThat(response.getStatus()).as(responseBody).isEqualTo(200);
            return JSON3.readTree(responseBody).at("/shards/0/0/shard").intValue();
        }
    }

    private static void createPitIndex(String index, String alias) throws IOException {
        sharedClient
                .indices()
                .create(c -> c.index(index)
                        .aliases(alias, a -> a)
                        .settings(s -> s.numberOfShards(1).numberOfReplicas(0))
                        .mappings(
                                m -> m.dynamic(DynamicMapping.Strict).properties("trace_id", p -> p.keyword(k -> k))));
    }

    private static void bulkPitDocuments(String index, List<String> traceIds) throws IOException {
        List<BulkOperation> operations = new ArrayList<>();
        for (String traceId : traceIds) {
            ObjectNode document = JSON3.createObjectNode().put("trace_id", traceId);
            operations.add(BulkOperation.of(
                    b -> b.create(c -> c.index(index).id(traceId).document(document))));
        }
        BulkResponse response = sharedClient.bulk(b -> b.operations(operations).refresh(Refresh.WaitFor));
        assertThat(response.errors()).isFalse();
        response.items().forEach(item -> assertThat(item.error()).isNull());
    }

    private static SearchRequest pitSearch(String pitId, int size, List<FieldValue> after) {
        SearchRequest.Builder builder = new SearchRequest.Builder()
                .pit(Pit.of(p -> p.id(pitId).keepAlive("1m")))
                .allowPartialSearchResults(false)
                .timeout("10s")
                .trackTotalHits(t -> t.enabled(true))
                .size(size)
                .sort(s -> s.field(f -> f.field("trace_id").order(SortOrder.Desc)));
        if (after != null) {
            builder.searchAfter(after);
        }
        return builder.build();
    }

    private static GetResponse<JsonNode> realtimeGet(String index, String id, String routing) throws IOException {
        if (routing == null) {
            return sharedClient.get(g -> g.index(index).id(id).realtime(true), JsonNode.class);
        }
        return sharedClient.get(g -> g.index(index).id(id).routing(routing).realtime(true), JsonNode.class);
    }

    private static List<String> sortedValues(String index, String field, SortOrder order) throws IOException {
        return sortedValues(index, field, order, "trace_id");
    }

    private static List<String> sortedValues(String index, String field, SortOrder order, String valueField)
            throws IOException {
        SearchResponse<JsonNode> response = strictSearch(
                sharedClient.search(
                        s -> s.index(index)
                                .sort(so -> so.field(f -> f.field(field).order(order))),
                        JsonNode.class),
                4);
        return response.hits().hits().stream()
                .map(hit -> hit.source().get(valueField).stringValue())
                .toList();
    }

    private static void assertSuccessfulShards(ShardStatistics shards, int expected) {
        assertThat(shards).isNotNull();
        assertThat(shards.total()).isEqualTo(expected);
        assertThat(shards.successful()).isEqualTo(expected);
        assertThat(shards.failed()).isZero();
    }

    private static void assertConflict(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        ResponseException.class, e -> assertThat(e.status()).isEqualTo(409));
    }
}
