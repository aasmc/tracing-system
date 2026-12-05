package ru.aasmc.opentelemetrydemo.idp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import ru.aasmc.opentelemetrydemo.account.AccountServiceApplication;
import ru.aasmc.opentelemetrydemo.audit.AuditServiceApplication;
import ru.aasmc.tracing.collector.ingest.IngesterApplication;
import ru.aasmc.tracing.collector.query.QueryApiApplication;
import ru.aasmc.tracing.testinfra.KafkaTopicsFixture;
import ru.aasmc.tracing.testinfra.LiquibaseMigrations;
import ru.aasmc.tracing.testinfra.TcContainers;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("Полный IdP → Kafka → TCS путь трёхшагового входа")
class IdpLoginE2EIT {

    private static final String SESSION_KEY = "idp.auth_session_id";
    private static final String CODE_KEY = "oauth.authorization_code";
    private static final String TOPIC = "otlp-traces-idp-e2e-" + UUID.randomUUID();
    private static final String DLQ_TOPIC = TOPIC + ".dlq";
    private static final String CONSUMER_GROUP = "tc-ingester-idp-e2e-" + UUID.randomUUID();
    private static final String STARTER_EXCLUSION = "ru.aasmc.tracing.starter.OtlpKafkaTracingAutoConfiguration";
    private static final List<ConfigurableApplicationContext> CONTEXTS = new ArrayList<>();
    private static final HttpClient HTTP =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private static final TestJwtIssuer ISSUER = TestJwtIssuer.instance();

    private static int idpPort;
    private static int accountPort;
    private static int auditPort;
    private static int ingesterPort;
    private static int queryPort;
    private static String readerToken;

    @BeforeAll
    static void startStack() {
        try {
            TcContainers.postgres();
            KafkaTopicsFixture.tcs().createTopic(TOPIC, 3).createTopic(DLQ_TOPIC, 3);
            List<Integer> ports = freePorts(5);
            idpPort = ports.get(0);
            accountPort = ports.get(1);
            auditPort = ports.get(2);
            ingesterPort = ports.get(3);
            queryPort = ports.get(4);
            readerToken = ISSUER.reader();

            start(IngesterApplication.class, ingesterPort, ingesterProperties());
            start(QueryApiApplication.class, queryPort, queryProperties());
            start(AuditServiceApplication.class, auditPort, businessProperties());
            start(AccountServiceApplication.class, accountPort, accountProperties());
            start(IdpServiceApplication.class, idpPort, idpProperties());
            for (int port : ports) {
                awaitHealth(port);
            }
        } catch (RuntimeException exception) {
            try {
                closeContexts();
            } catch (RuntimeException closeFailure) {
                exception.addSuppressed(closeFailure);
            }
            throw exception;
        }
    }

    @AfterAll
    static void stopStack() {
        closeContexts();
    }

    @Test
    @DisplayName("Три HTTP-запроса дают три связанных распределённых трейса в защищённом Query API")
    void completeLoginIsVisibleAsThreeDistributedTraces() {
        JsonNode first = post(
                idpPort,
                "/demo/login/first-factor",
                Map.of("clientId", "bookstore-web", "username", "u-42", "password", "secret"));
        String sessionId = first.get("sessionId").asString();
        JsonNode second = post(
                idpPort, "/demo/login/second-factor", Map.of("sessionId", sessionId, "otp", "123456", "attempt", 1));
        String code = second.get("authorizationCode").asString();
        JsonNode token = post(idpPort, "/demo/login/token", Map.of("clientId", "bookstore-web", "code", code));
        assertThat(token.get("status").asString()).isEqualTo("TOKEN_ISSUED");
        String codeHash = Hashes.sha256(code);
        String operationPath = "/api/v2/business-operations/idp.login?key=" + SESSION_KEY + "&value="
                + URLEncoder.encode(sessionId, StandardCharsets.UTF_8);

        assertThat(status(queryPort, operationPath)).isEqualTo(401);
        JsonNode operation = await().atMost(Duration.ofSeconds(60))
                .pollInterval(Duration.ofMillis(500))
                .until(
                        () -> authorizedJson(queryPort, operationPath),
                        view -> view.get("traces").size() == 3);

        assertThat(operation.get("definition").asString()).isEqualTo("idp.login");
        assertThat(operation.get("primaryValues"))
                .extracting(JsonNode::asString)
                .containsExactly(sessionId);
        assertThat(operation.get("hasErrors").asBoolean()).isFalse();
        assertThat(operation.get("truncated").asBoolean()).isFalse();
        JsonNode traces = operation.get("traces");
        assertThat(traces).hasSize(3);
        assertThat(traces)
                .extracting(trace -> trace.get("summary").get("traceId").asString())
                .doesNotHaveDuplicates();

        assertTrace(
                traces.get(0),
                "/demo/login/first-factor",
                List.of("account-service", "audit-service", "idp-service"),
                Map.of(SESSION_KEY, sessionId));
        JsonNode secondTrace = assertTrace(
                traces.get(1),
                "/demo/login/second-factor",
                List.of("account-service", "audit-service", "idp-service"),
                Map.of(SESSION_KEY, sessionId, CODE_KEY, codeHash));
        assertTrace(
                traces.get(2),
                "/demo/login/token",
                List.of("audit-service", "idp-service"),
                Map.of(CODE_KEY, codeHash));
        assertOtpAttemptIsStoredButNotIndexed(secondTrace);
    }

    private JsonNode assertTrace(
            JsonNode operationTrace, String rootPath, List<String> services, Map<String, String> linkingValues) {
        JsonNode summary = operationTrace.get("summary");
        assertThat(summary.get("rootServiceName").asString()).isEqualTo("idp-service");
        assertThat(summary.get("rootSpanName").asString()).isEqualTo("http post " + rootPath);
        assertThat(summary.get("rootSpanFound").asBoolean()).isTrue();
        assertThat(summary.get("errorCount").asInt()).isZero();
        assertThat(summary.get("serviceNames")).extracting(JsonNode::asString).containsExactlyElementsOf(services);
        Map<String, String> actualLinks = new HashMap<>();
        operationTrace
                .get("linkingValues")
                .forEach(link -> actualLinks.put(
                        link.get("key").asString(), link.get("value").asString()));
        assertThat(actualLinks).isEqualTo(linkingValues);

        String traceId = summary.get("traceId").asString();
        JsonNode trace = authorizedJson(queryPort, "/api/v2/traces/" + traceId);
        assertThat(trace.get("traceId").asString()).isEqualTo(traceId);
        assertThat(trace.get("truncated").asBoolean()).isFalse();
        assertThat(trace.get("spans"))
                .extracting(span -> span.get("spanId").asString())
                .doesNotHaveDuplicates();
        assertThat(trace.get("spans"))
                .extracting(span -> span.get("serviceName").asString())
                .allMatch(services::contains);
        assertThat(trace.get("spans"))
                .extracting(span -> span.get("statusCode").asString())
                .doesNotContain("ERROR");
        assertThat(trace.get("spans"))
                .filteredOn(span -> span.get("parentSpanId").isNull())
                .singleElement()
                .satisfies(root -> {
                    assertThat(root.get("name").asString()).isEqualTo("http post " + rootPath);
                    assertThat(root.get("serviceName").asString()).isEqualTo("idp-service");
                });
        return trace;
    }

    private void assertOtpAttemptIsStoredButNotIndexed(JsonNode secondTrace) {
        List<JsonNode> attempts = new ArrayList<>();
        for (JsonNode span : secondTrace.get("spans")) {
            for (JsonNode attribute : span.get("attributes")) {
                if (attribute.get("key").asString().equals("otp.attempt")) {
                    attempts.add(attribute);
                }
            }
        }
        assertThat(attempts).hasSize(2);
        assertThat(attempts).allSatisfy(attribute -> {
            assertThat(attribute.get("type").asString()).isEqualTo("int");
            assertThat(attribute.get("value").asString()).isEqualTo("1");
        });

        JsonNode keys = authorizedJson(queryPort, "/api/v2/attribute-keys");
        assertThat(keys)
                .extracting(JsonNode::asString)
                .contains(SESSION_KEY, CODE_KEY, "user_id", "client_id", "auth.factor")
                .doesNotContain("otp.attempt");
        JsonNode search = authorizedJson(queryPort, "/api/v2/traces?attr.otp.attempt=1");
        assertThat(search.get("traces")).isEmpty();
    }

    private static Map<String, Object> ingesterProperties() {
        Map<String, Object> properties = new HashMap<>();
        properties.put("spring.datasource.url", TcContainers.postgres().getJdbcUrl());
        properties.put("spring.datasource.username", "tc_ingester");
        properties.put("spring.datasource.password", LiquibaseMigrations.passwordOf("tc_ingester"));
        properties.put("spring.datasource.hikari.maximum-pool-size", 4);
        properties.put("spring.kafka.bootstrap-servers", TcContainers.kafka().getBootstrapServers());
        properties.put("spring.kafka.consumer.group-id", CONSUMER_GROUP);
        properties.put("spring.kafka.listener.concurrency", 3);
        properties.put("tcs.ingest.topic", TOPIC);
        properties.put("tcs.ingest.dead-letter-topic", DLQ_TOPIC);
        properties.put("tcs.retention.maintenance-interval", "1h");
        properties.put("management.otlp.metrics.export.enabled", false);
        // В боевой jar ingester'а демонстрационный стартер не входит; исключаем только его автоконфигурацию.
        properties.put("spring.autoconfigure.exclude", STARTER_EXCLUSION);
        return properties;
    }

    private static Map<String, Object> queryProperties() {
        Map<String, Object> properties = new HashMap<>();
        properties.put("spring.datasource.url", TcContainers.postgres().getJdbcUrl());
        properties.put("spring.datasource.username", "tc_query");
        properties.put("spring.datasource.password", LiquibaseMigrations.passwordOf("tc_query"));
        properties.put("spring.datasource.hikari.maximum-pool-size", 4);
        properties.put("spring.security.oauth2.resourceserver.jwt.issuer-uri", ISSUER.issuerUri());
        properties.put("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", ISSUER.jwkSetUri());
        properties.put("spring.security.oauth2.resourceserver.jwt.audiences", "tcs-api");
        properties.put("tcs.business-operations.definitions[0].name", "idp.login");
        properties.put("tcs.business-operations.definitions[0].description", "One end-user login at the IdP");
        properties.put("tcs.business-operations.definitions[0].keys[0]", SESSION_KEY);
        properties.put("tcs.business-operations.definitions[0].keys[1]", CODE_KEY);
        properties.put("tcs.query.attribute-keys-cache-ttl", "1s");
        properties.put("management.otlp.metrics.export.enabled", false);
        properties.put("spring.autoconfigure.exclude", STARTER_EXCLUSION);
        return properties;
    }

    private static Map<String, Object> accountProperties() {
        Map<String, Object> properties = businessProperties();
        properties.put("account.downstream.audit.base-url", "http://127.0.0.1:" + auditPort);
        return properties;
    }

    private static Map<String, Object> idpProperties() {
        Map<String, Object> properties = businessProperties();
        properties.put("idp.downstream.account.base-url", "http://127.0.0.1:" + accountPort);
        properties.put("idp.downstream.audit.base-url", "http://127.0.0.1:" + auditPort);
        return properties;
    }

    private static Map<String, Object> businessProperties() {
        Map<String, Object> properties = new HashMap<>();
        properties.put("tcs.tracing.topic", TOPIC);
        properties.put(
                "tcs.tracing.kafka.bootstrap-servers", TcContainers.kafka().getBootstrapServers());
        properties.put(
                "spring.autoconfigure.exclude",
                String.join(
                        ",",
                        "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
                        "org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration",
                        "org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration",
                        "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration",
                        "org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration",
                        "org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration",
                        "org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration"));
        return properties;
    }

    private static void start(Class<?> application, int port, Map<String, Object> properties) {
        Map<String, Object> configuration = new HashMap<>(properties);
        configuration.put("server.port", port);
        configuration.put("spring.main.banner-mode", "off");
        configuration.put("spring.liquibase.enabled", false);
        configuration.put("spring.config.location", "optional:file:" + configurationLocation(application));
        String[] arguments = configuration.entrySet().stream()
                .map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
                .toArray(String[]::new);
        CONTEXTS.add(new SpringApplicationBuilder(application)
                .registerShutdownHook(false)
                .properties(configuration)
                .run(arguments));
    }

    private static String configurationLocation(Class<?> application) {
        if (application == IngesterApplication.class) {
            return "../../tcs-v2/tc-ingester/src/main/resources/application.yaml";
        }
        if (application == QueryApiApplication.class) {
            return "../../tcs-v2/tc-query-api/src/main/resources/application.yaml";
        }
        if (application == AccountServiceApplication.class) {
            return "../account-service/src/main/resources/application.yaml";
        }
        if (application == AuditServiceApplication.class) {
            return "../audit-service/src/main/resources/application.yaml";
        }
        return "src/main/resources/application.yaml";
    }

    private static void closeContexts() {
        RuntimeException failure = null;
        for (int index = CONTEXTS.size() - 1; index >= 0; index--) {
            try {
                CONTEXTS.get(index).close();
            } catch (RuntimeException exception) {
                if (failure == null) {
                    failure = exception;
                } else {
                    failure.addSuppressed(exception);
                }
            }
        }
        CONTEXTS.clear();
        if (failure != null) {
            throw failure;
        }
    }

    private static void awaitHealth(int port) {
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(250))
                .until(() -> healthStatus(port), status -> status == 200);
    }

    private static int healthStatus(int port) {
        try {
            return HTTP.send(
                            HttpRequest.newBuilder(uri(port, "/actuator/health"))
                                    .timeout(Duration.ofSeconds(2))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString())
                    .statusCode();
        } catch (IOException exception) {
            return -1;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for application health", exception);
        }
    }

    private JsonNode post(int port, String path, Object request) {
        try {
            HttpResponse<String> response = HTTP.send(
                    HttpRequest.newBuilder(uri(port, path))
                            .timeout(Duration.ofSeconds(10))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    JsonMapper.shared().writeValueAsString(request), StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new AssertionError(
                        "HTTP " + response.statusCode() + ", body=" + response.body() + ", uri=" + response.uri());
            }
            assertThat(response.statusCode()).isEqualTo(200);
            return JsonMapper.shared().readTree(response.body());
        } catch (IOException exception) {
            throw new UncheckedIOException("HTTP POST failed: " + path, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("HTTP POST interrupted: " + path, exception);
        }
    }

    private static int status(int port, String path) {
        try {
            return HTTP.send(
                            HttpRequest.newBuilder(uri(port, path))
                                    .timeout(Duration.ofSeconds(10))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString())
                    .statusCode();
        } catch (IOException exception) {
            throw new UncheckedIOException("HTTP GET failed: " + path, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("HTTP GET interrupted: " + path, exception);
        }
    }

    private static JsonNode authorizedJson(int port, String path) {
        try {
            HttpResponse<String> response = HTTP.send(
                    HttpRequest.newBuilder(uri(port, path))
                            .timeout(Duration.ofSeconds(10))
                            .header("Authorization", "Bearer " + readerToken)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            return JsonMapper.shared().readTree(response.body());
        } catch (IOException exception) {
            throw new UncheckedIOException("Authorized HTTP GET failed: " + path, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Authorized HTTP GET interrupted: " + path, exception);
        }
    }

    private static URI uri(int port, String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private static List<Integer> freePorts(int count) {
        List<ServerSocket> sockets = new ArrayList<>();
        try {
            for (int index = 0; index < count; index++) {
                sockets.add(new ServerSocket(0));
            }
            List<Integer> ports =
                    sockets.stream().map(ServerSocket::getLocalPort).toList();
            for (ServerSocket socket : sockets) {
                socket.close();
            }
            return ports;
        } catch (IOException exception) {
            for (ServerSocket socket : sockets) {
                try {
                    socket.close();
                } catch (IOException closeFailure) {
                    exception.addSuppressed(closeFailure);
                }
            }
            throw new UncheckedIOException("Cannot allocate application ports", exception);
        }
    }
}
