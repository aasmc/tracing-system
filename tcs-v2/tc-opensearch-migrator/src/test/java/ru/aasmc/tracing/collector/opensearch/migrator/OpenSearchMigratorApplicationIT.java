package ru.aasmc.tracing.collector.opensearch.migrator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.generic.Requests;
import org.opensearch.client.opensearch.generic.Response;
import org.opensearch.client.transport.OpenSearchTransport;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import ru.aasmc.tracing.collector.opensearch.OpenSearchClientConfiguration;
import ru.aasmc.tracing.testinfra.TcContainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OpenSearchMigratorApplicationIT {

    private static final String PREFIX = "tc-test-migrator";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-07T21:43:21Z"), ZoneOffset.UTC);
    private static final JsonMapper JSON = JsonMapper.builder().build();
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

    private static AnnotationConfigApplicationContext clientContext;
    private static OpenSearchClient client;

    @BeforeAll
    static void startClient() throws Exception {
        clientContext = new AnnotationConfigApplicationContext();
        clientContext
                .getEnvironment()
                .getPropertySources()
                .addFirst(new MapPropertySource(
                        "test",
                        Map.of(
                                "tcs.opensearch.uris", TcContainers.openSearch().getHttpHostAddress(),
                                "tcs.opensearch.insecure", "true",
                                "tcs.opensearch.hostname-verification", "false")));
        clientContext.register(OpenSearchClientConfiguration.class);
        clientContext.refresh();
        client = clientContext.getBean(OpenSearchClient.class);
        cleanup();
    }

    @AfterAll
    static void closeClient() throws Exception {
        if (client != null) {
            cleanup();
        }
        if (clientContext != null) {
            clientContext.close();
        }
    }

    @BeforeEach
    void resetBeforeTest() throws IOException {
        cleanup();
    }

    @AfterEach
    void cleanupAfterTest() throws IOException {
        cleanup();
    }

    @Test
    @DisplayName("Два последовательных запуска job оставляют идентичные templates, indices и aliases")
    void given_oneRealNode_when_jobRunsTwice_then_schemaSnapshotsAreIdentical() throws IOException {
        runJob();
        JsonNode templates = json("GET", "/_index_template/" + PREFIX + "-*-v1");
        JsonNode mappings = json("GET", "/" + PREFIX + "-*/_mapping");
        JsonNode aliases = json("GET", "/_alias/" + PREFIX + "-*-read-v1");
        assertThat(templates.get("index_templates").size()).isEqualTo(12);
        assertThat(mappings.size()).isEqualTo(15);
        assertThat(aliases.size()).isEqualTo(6);

        runJob();

        assertThat(json("GET", "/_index_template/" + PREFIX + "-*-v1")).isEqualTo(templates);
        assertThat(json("GET", "/" + PREFIX + "-*/_mapping")).isEqualTo(mappings);
        assertThat(json("GET", "/_alias/" + PREFIX + "-*-read-v1")).isEqualTo(aliases);
    }

    @Test
    @DisplayName("Ошибка provisioning сохраняет исходное исключение и закрывает context/transport")
    void given_conflictingTemplate_when_jobFails_then_contextAndTransportAreClosed() throws IOException {
        String template = PREFIX + "-span-v1";
        String body = "{\"index_patterns\":[\"" + PREFIX + "-span-v1-*\"],\"template\":{\"mappings\":{"
                + "\"dynamic\":\"strict\",\"properties\":{\"schema_version\":{\"type\":\"integer\"}}}}}";
        try (Response response = client.generic()
                .execute(Requests.builder()
                        .method("PUT")
                        .endpoint("/_index_template/" + template)
                        .json(body)
                        .build())) {
            assertThat(response.getStatus()).isEqualTo(200);
        }
        AtomicReference<ConfigurableApplicationContext> failedContext = new AtomicReference<>();
        AtomicReference<OpenSearchTransport> transport = new AtomicReference<>();
        SpringApplication application = new SpringApplication(OpenSearchMigratorApplication.class);
        application.addInitializers((GenericApplicationContext context) -> {
            context.registerBean(Clock.class, () -> CLOCK);
            context.addApplicationListener((ApplicationListener<ContextRefreshedEvent>) event -> {
                failedContext.set((ConfigurableApplicationContext) event.getApplicationContext());
                transport.set(event.getApplicationContext().getBean(OpenSearchTransport.class));
            });
        });

        assertThatThrownBy(() -> OpenSearchMigratorApplication.run(application, jobArgs()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Incompatible index template")
                .hasMessageContaining(template);

        assertThat(failedContext.get().isActive()).isFalse();
        OpenSearchClient closedClient = new OpenSearchClient(transport.get());
        assertThatThrownBy(closedClient::info)
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("Connection pool shut down");
    }

    private static void runJob() {
        SpringApplication application = new SpringApplication(OpenSearchMigratorApplication.class);
        application.addInitializers(
                (GenericApplicationContext context) -> context.registerBean(Clock.class, () -> CLOCK));
        OpenSearchMigratorApplication.run(application, jobArgs());
    }

    private static String[] jobArgs() {
        return new String[] {
            "--spring.main.web-application-type=none",
            "--spring.main.banner-mode=off",
            "--logging.level.root=WARN",
            "--tcs.opensearch.uris=" + TcContainers.openSearch().getHttpHostAddress(),
            "--tcs.opensearch.username=admin",
            "--tcs.opensearch.password=admin",
            "--tcs.opensearch.insecure=true",
            "--tcs.opensearch.hostname-verification=false",
            "--tcs.opensearch.schema.prefix=" + PREFIX
        };
    }

    private static JsonNode json(String method, String endpoint) throws IOException {
        try (Response response = client.generic()
                .execute(Requests.builder().method(method).endpoint(endpoint).build())) {
            assertThat(response.getStatus()).isEqualTo(200);
            return JSON.readTree(response.getBody().orElseThrow().bodyAsString());
        }
    }

    private static void cleanup() throws IOException {
        client.indices().delete(d -> d.index(PREFIX + "-*").ignoreUnavailable(true));
        for (String template : TEMPLATES) {
            if (client.indices()
                    .existsIndexTemplate(e -> e.name(PREFIX + "-" + template + "-v1"))
                    .value()) {
                client.indices().deleteIndexTemplate(d -> d.name(PREFIX + "-" + template + "-v1"));
            }
        }
    }
}
