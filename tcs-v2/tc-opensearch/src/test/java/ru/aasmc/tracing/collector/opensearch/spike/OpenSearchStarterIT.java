package ru.aasmc.tracing.collector.opensearch.spike;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.json.JsonpMapper;
import org.opensearch.client.json.jackson3.JacksonJsonpMapper;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.Refresh;
import org.opensearch.client.opensearch.core.GetResponse;
import org.opensearch.client.transport.OpenSearchTransport;
import org.opensearch.client.transport.httpclient5.ApacheHttpClient5Transport;
import org.opensearch.spring.boot.autoconfigure.OpenSearchProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.elasticsearch.autoconfigure.DataElasticsearchAutoConfiguration;
import org.springframework.boot.elasticsearch.autoconfigure.ElasticsearchClientAutoConfiguration;
import org.springframework.boot.elasticsearch.autoconfigure.ElasticsearchRestClientAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.util.ClassUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

class OpenSearchStarterIT {

    @BeforeAll
    static void startCluster() {
        OpenSearchCompatibilityIT.startSharedCluster();
    }

    @Test
    @DisplayName("Starter создаёт native client и Jackson 3 mapper, но использует устаревший transport")
    void given_starterAutoConfiguration_when_realCrudExecuted_then_actualTransportMappersAndBeansAreExposed()
            throws Exception {
        ConfigurableApplicationContext context = new SpringApplication(SpikeApplication.class)
                .run(
                        "--spring.main.web-application-type=none",
                        "--spring.main.banner-mode=off",
                        "--logging.level.root=WARN",
                        "--opensearch.uris=" + OpenSearchCompatibilityIT.httpUri(),
                        "--opensearch.connection-timeout=2s",
                        "--opensearch.socket-timeout=10s");
        String index = "spike-starter-crud";
        try {
            assertThat(context.getBeanNamesForType(DataElasticsearchAutoConfiguration.class))
                    .isEmpty();
            assertThat(context.getBeanNamesForType(ElasticsearchClientAutoConfiguration.class))
                    .isEmpty();
            assertThat(context.getBeanNamesForType(ElasticsearchRestClientAutoConfiguration.class))
                    .isEmpty();
            assertThat(ClassUtils.isPresent(
                            "co.elastic.clients.elasticsearch.ElasticsearchClient", context.getClassLoader()))
                    .isFalse();
            assertThat(ClassUtils.isPresent("org.opensearch.client.RestHighLevelClient", context.getClassLoader()))
                    .isFalse();

            OpenSearchTransport transport = context.getBean(OpenSearchTransport.class);
            assertThat(context.getBeanNamesForType(OpenSearchTransport.class)).hasSize(1);
            assertThat(context.getBeanNamesForType(OpenSearchClient.class)).hasSize(1);
            assertThat(transport.getClass().getName())
                    .isEqualTo("org.opensearch.client.transport.rest_client.RestClientTransport");
            assertThat(transport).isNotInstanceOf(ApacheHttpClient5Transport.class);

            ObjectMapper applicationMapper = context.getBean(ObjectMapper.class);
            JsonpMapper jsonpMapper = context.getBean(JsonpMapper.class);
            assertThat(applicationMapper.getClass().getName()).isEqualTo("tools.jackson.databind.json.JsonMapper");
            assertThat(context.getBeanNamesForType(com.fasterxml.jackson.databind.ObjectMapper.class))
                    .isEmpty();
            assertThat(jsonpMapper).isInstanceOf(JacksonJsonpMapper.class);
            assertThat(transport.jsonpMapper()).isSameAs(jsonpMapper);
            assertThat(((JacksonJsonpMapper) jsonpMapper).objectMapper()).isNotSameAs(applicationMapper);
            OpenSearchProperties properties = context.getBean(OpenSearchProperties.class);
            assertThat(properties.getConnectionTimeout()).isEqualTo(Duration.ofSeconds(2));
            assertThat(properties.getSocketTimeout()).isEqualTo(Duration.ofSeconds(10));

            OpenSearchClient client = context.getBean(OpenSearchClient.class);
            client.indices()
                    .create(c -> c.index(index)
                            .settings(s -> s.numberOfShards(1).numberOfReplicas(0))
                            .mappings(m -> m.properties("trace_id", p -> p.keyword(k -> k))
                                    .properties("state", p -> p.keyword(k -> k))));
            ObjectNode original = applicationMapper
                    .createObjectNode()
                    .put("trace_id", "f0000000000000000000000000000001")
                    .put("state", "created");
            assertThat(client.create(c -> c.index(index)
                                    .id("starter-document")
                                    .document(original)
                                    .refresh(Refresh.True))
                            .result()
                            .jsonValue())
                    .isEqualTo("created");
            GetResponse<JsonNode> created =
                    client.get(g -> g.index(index).id("starter-document").realtime(true), JsonNode.class);
            assertThat(created.found()).isTrue();
            assertThat(created.source()).isEqualTo(original);

            ObjectNode update = applicationMapper.createObjectNode().put("state", "updated");
            client.update(
                    u -> u.index(index)
                            .id("starter-document")
                            .doc(update)
                            .ifSeqNo(created.seqNo())
                            .ifPrimaryTerm(created.primaryTerm())
                            .refresh(Refresh.True),
                    JsonNode.class);
            GetResponse<JsonNode> updated =
                    client.get(g -> g.index(index).id("starter-document").realtime(true), JsonNode.class);
            assertThat(updated.source().get("state").stringValue()).isEqualTo("updated");
            assertThat(client.delete(d -> d.index(index)
                                    .id("starter-document")
                                    .ifSeqNo(updated.seqNo())
                                    .ifPrimaryTerm(updated.primaryTerm())
                                    .refresh(Refresh.True))
                            .result()
                            .jsonValue())
                    .isEqualTo("deleted");
            assertThat(client.get(g -> g.index(index).id("starter-document").realtime(true), JsonNode.class)
                            .found())
                    .isFalse();
            client.indices().delete(d -> d.index(index));
        } finally {
            try {
                OpenSearchCompatibilityIT.client()
                        .indices()
                        .delete(d -> d.index(index).ignoreUnavailable(true));
            } finally {
                context.close();
            }
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(
            exclude = {
                DataElasticsearchAutoConfiguration.class,
                ElasticsearchRestClientAutoConfiguration.class,
                ElasticsearchClientAutoConfiguration.class,
                DataSourceAutoConfiguration.class
            })
    static class SpikeApplication {}
}
