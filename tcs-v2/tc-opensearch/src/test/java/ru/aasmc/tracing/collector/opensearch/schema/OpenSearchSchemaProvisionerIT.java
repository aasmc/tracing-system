package ru.aasmc.tracing.collector.opensearch.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.OpenSearchException;
import org.opensearch.client.opensearch._types.Refresh;
import org.opensearch.client.opensearch.core.GetResponse;
import org.opensearch.client.opensearch.generic.Requests;
import org.opensearch.client.opensearch.generic.Response;
import ru.aasmc.tracing.collector.opensearch.spike.OpenSearchCompatibilityIT;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OpenSearchSchemaProvisionerIT {

    private static final String PREFIX = "tc-test-schema";
    private static final Instant NOW = Instant.parse("2026-12-07T21:43:21Z");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> FAMILIES = List.of("span", "attribute", "resource");
    private static final List<String> TEMPLATES = List.of(
            "span",
            "attribute",
            "resource",
            "important-span",
            "important-attribute",
            "important-resource",
            "important-registry",
            "settings",
            "operation",
            "operation-work",
            "operation-checkpoint",
            "lease");

    private static OpenSearchClient client;

    private final OpenSearchSchemaProvisioner provisioner =
            new OpenSearchSchemaProvisioner(client, PREFIX, Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeAll
    static void startCluster() {
        OpenSearchCompatibilityIT.startSharedCluster();
        client = OpenSearchCompatibilityIT.client();
    }

    @BeforeEach
    void resetTestResources() throws IOException {
        cleanup();
    }

    @AfterAll
    static void cleanupAfterClass() throws IOException {
        cleanup();
        request("PUT", "/_cluster/settings", "{\"persistent\":{\"action.auto_create_index\":null}}", 200)
                .close();
    }

    @Test
    @DisplayName("Повторный provisioning сохраняет templates, mappings и aliases без изменений")
    void given_provisionedSchema_when_repeated_then_resourcesAreIdentical() throws IOException {
        provisioner.provision();
        JsonNode templates = json("GET", "/_index_template/" + PREFIX + "-*-v1", null, 200);
        JsonNode mappings = json("GET", "/" + PREFIX + "-*/_mapping", null, 200);
        JsonNode aliases = json("GET", "/_alias/" + PREFIX + "-*-read-v1", null, 200);

        assertThat(templates.get("index_templates")).hasSize(12);
        assertThat(mappings.size()).isEqualTo(15);
        assertThat(aliases.size()).isEqualTo(6);
        for (String family : FAMILIES) {
            String current =
                    IndexNames.bucket(PREFIX + "-" + family + "-v1-", NOW).name();
            String future = IndexNames.bucket(PREFIX + "-" + family + "-v1-", NOW.plusSeconds(600))
                    .name();
            assertThat(aliases.has(current)).isTrue();
            assertThat(aliases.has(future)).isTrue();
            assertThat(aliases.get(current).get("aliases").has(PREFIX + "-" + family + "-read-v1"))
                    .isTrue();
        }
        JsonNode settings = json("GET", "/" + PREFIX + "-*/_settings", null, 200);
        settings.properties().forEach(entry -> {
            JsonNode index = entry.getValue().get("settings").get("index");
            assertThat(index.get("number_of_shards").stringValue()).isEqualTo("1");
            assertThat(index.get("number_of_replicas").stringValue()).isEqualTo("0");
            assertThat(index.get("translog").get("durability").stringValue()).isEqualTo("request");
            assertThat(index.get("refresh_interval").stringValue()).isEqualTo("1s");
        });

        provisioner.provision();

        assertThat(json("GET", "/_index_template/" + PREFIX + "-*-v1", null, 200))
                .isEqualTo(templates);
        assertThat(json("GET", "/" + PREFIX + "-*/_mapping", null, 200)).isEqualTo(mappings);
        assertThat(json("GET", "/_alias/" + PREFIX + "-*-read-v1", null, 200)).isEqualTo(aliases);
    }

    @Test
    @DisplayName("Important registry содержит состояние DELETING, expiry и fencing token для CAS cleanup")
    void given_importantRegistry_when_provisioned_then_deletionCasFieldsAreMapped() throws IOException {
        provisioner.provision();
        String index = PREFIX + "-important-registry-v1";

        JsonNode properties = json("GET", "/" + index + "/_mapping", null, 200)
                .get(index)
                .get("mappings")
                .get("properties");

        assertThat(properties.get("state").get("type").stringValue()).isEqualTo("keyword");
        assertThat(properties.get("deletion_fencing_token").get("type").stringValue())
                .isEqualTo("long");
        assertThat(properties.get("expires_at").get("type").stringValue()).isEqualTo("date_nanos");
        assertThat(properties.get("deleting_since").get("type").stringValue()).isEqualTo("date_nanos");
    }

    @Test
    @DisplayName("Удалённый текущий bucket создаётся повторно и возвращается в read alias")
    void given_missingCurrentBucket_when_reprovisioned_then_bucketAndAliasAreRestored() throws IOException {
        provisioner.provision();
        String current = IndexNames.bucket(PREFIX + "-span-v1-", NOW).name();
        request("DELETE", "/" + current, null, 200).close();

        provisioner.provision();

        assertThat(json("GET", "/_alias/" + PREFIX + "-span-read-v1", null, 200).has(current))
                .isTrue();
    }

    @Test
    @DisplayName("Конфликтующий template не перезаписывается и роняет provisioning")
    void given_incompatibleTemplate_when_provisioned_then_failsWithoutOverwritingIt() throws IOException {
        String body = """
                {"index_patterns":["%s-span-v1-*"],"template":{"mappings":{"dynamic":"strict",
                "properties":{"schema_version":{"type":"integer"}}}}}
                """.formatted(PREFIX);
        request("PUT", "/_index_template/" + PREFIX + "-span-v1", body, 200).close();
        JsonNode before = json("GET", "/_index_template/" + PREFIX + "-span-v1", null, 200);

        assertThatThrownBy(provisioner::provision)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Incompatible index template")
                .hasMessageContaining(PREFIX + "-span-v1");
        assertThat(json("GET", "/_index_template/" + PREFIX + "-span-v1", null, 200))
                .isEqualTo(before);
    }

    @Test
    @DisplayName("Существующий индекс с несовместимым mapping не изменяется")
    void given_incompatiblePermanentIndex_when_provisioned_then_failsWithoutMutation() throws IOException {
        String index = PREFIX + "-settings-v1";
        request(
                        "PUT",
                        "/" + index,
                        "{\"mappings\":{\"dynamic\":\"strict\",\"properties\":{\"schema_version\":{\"type\":\"integer\"}}}}",
                        200)
                .close();
        JsonNode before = json("GET", "/" + index + "/_mapping", null, 200);

        assertThatThrownBy(provisioner::provision)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Incompatible index mapping")
                .hasMessageContaining(index);
        assertThat(json("GET", "/" + index + "/_mapping", null, 200)).isEqualTo(before);
    }

    @Test
    @DisplayName("Неканонический concrete index в версионном семействе отклоняется")
    void given_invalidConcreteIndex_when_provisioned_then_failsLoudly() throws IOException {
        String invalid = PREFIX + "-span-v1-invalid";
        request("PUT", "/" + invalid, "{}", 200).close();

        assertThatThrownBy(provisioner::provision)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid OpenSearch bucket name")
                .hasMessageContaining(invalid);
    }

    @Test
    @DisplayName("Read alias исправляется атомарно без постороннего concrete index")
    void given_aliasPointingToControlIndex_when_reprovisioned_then_onlyOrdinaryBucketsRemain() throws IOException {
        provisioner.provision();
        String alias = PREFIX + "-span-read-v1";
        String control = PREFIX + "-settings-v1";
        request(
                        "POST",
                        "/_aliases",
                        "{\"actions\":[{\"add\":{\"index\":\"" + control + "\",\"alias\":\"" + alias + "\"}}]}",
                        200)
                .close();

        provisioner.provision();

        JsonNode aliases = json("GET", "/_alias/" + alias, null, 200);
        assertThat(aliases.has(control)).isFalse();
        assertThat(aliases.has(IndexNames.bucket(PREFIX + "-span-v1-", NOW).name()))
                .isTrue();
    }

    @Test
    @DisplayName("Strict root запрещает неизвестные поля, dynamic:false сохраняет OTLP JSON, auto-create выключен")
    void given_provisionedSpan_when_invalidAndUnknownDocumentsWritten_then_schemaIsEnforced() throws IOException {
        provisioner.provision();
        String index = IndexNames.bucket(PREFIX + "-span-v1-", NOW).name();
        Map<String, Object> document = Map.of(
                "schema_version",
                1,
                "trace_id",
                "f0000000000000000000000000000001",
                "content_hash",
                "abc123",
                "attributes",
                Map.of("unknown", Map.of("nested", true)));

        client.index(i -> i.index(index)
                .id("valid")
                .routing("f0000000000000000000000000000001")
                .document(document)
                .refresh(Refresh.True));
        GetResponse<JsonNode> stored = client.get(
                g -> g.index(index)
                        .id("valid")
                        .routing("f0000000000000000000000000000001")
                        .realtime(true),
                JsonNode.class);
        assertThat(stored.source()
                        .get("attributes")
                        .get("unknown")
                        .get("nested")
                        .booleanValue())
                .isTrue();
        assertThatThrownBy(() -> client.index(i -> i.index(index)
                        .id("invalid")
                        .routing("f0000000000000000000000000000001")
                        .document(Map.of("schema_version", 1, "unknown_root", true))
                        .refresh(Refresh.True)))
                .isInstanceOf(OpenSearchException.class)
                .hasMessageContaining("strict_dynamic_mapping_exception");
        assertThatThrownBy(() -> client.index(i ->
                        i.index(PREFIX + "-unprovisioned-v1").id("auto-created").document(Map.of("schema_version", 1))))
                .isInstanceOf(OpenSearchException.class)
                .hasMessageContaining("index_not_found_exception");
        assertThat(json("GET", "/" + index + "/_mapping", null, 200)
                        .get(index)
                        .get("mappings")
                        .get("properties")
                        .get("attributes")
                        .get("dynamic")
                        .stringValue())
                .isEqualTo("false");
    }

    private static void cleanup() throws IOException {
        request("DELETE", "/" + PREFIX + "-*", null, 200, 404).close();
        for (String template : TEMPLATES) {
            request("DELETE", "/_index_template/" + PREFIX + "-" + template + "-v1", null, 200, 404)
                    .close();
        }
    }

    private static JsonNode json(String method, String endpoint, String body, int... statuses) throws IOException {
        try (Response response = request(method, endpoint, body, statuses)) {
            return JSON.readTree(response.getBody().orElseThrow().bodyAsString());
        }
    }

    private static Response request(String method, String endpoint, String body, int... statuses) throws IOException {
        Requests.JsonBodyBuilder builder = Requests.builder().method(method).endpoint(endpoint);
        if (body != null) {
            builder.json(body);
        }
        Response response = client.generic().execute(builder.build());
        assertThat(response.getStatus())
                .as(response.getReason())
                .isIn(Arrays.stream(statuses).boxed().toList());
        return response;
    }
}
