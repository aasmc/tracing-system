package ru.aasmc.tracing.collector.opensearch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.List;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.generic.Requests;
import org.opensearch.client.opensearch.generic.Response;
import org.opensearch.client.transport.OpenSearchTransport;
import org.opensearch.client.transport.httpclient5.ApacheHttpClient5Transport;
import org.opensearch.testcontainers.OpenSearchContainer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;
import org.springframework.transaction.PlatformTransactionManager;

@SpringBootTest(classes = OpenSearchClientConfigurationIT.TestApplication.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class OpenSearchClientConfigurationIT {

    private static OpenSearchContainer<?> container;

    private final OpenSearchClient client;
    private final OpenSearchTransport transport;
    private final HealthIndicator healthIndicator;
    private final OpenSearchProperties properties;
    private final ApplicationContext context;

    OpenSearchClientConfigurationIT(
            OpenSearchClient client,
            OpenSearchTransport transport,
            @Qualifier("openSearchHealthIndicator") HealthIndicator healthIndicator,
            OpenSearchProperties properties,
            ApplicationContext context) {
        this.client = client;
        this.transport = transport;
        this.healthIndicator = healthIndicator;
        this.properties = properties;
        this.context = context;
    }

    @BeforeAll
    static void startContainer() {
        container = new OpenSearchContainer<>("opensearchproject/opensearch:3.10.1")
                .withEnv("discovery.type", "single-node")
                .withEnv("DISABLE_SECURITY_PLUGIN", "true")
                .withEnv("DISABLE_INSTALL_DEMO_CONFIG", "true")
                .withEnv("OPENSEARCH_JAVA_OPTS", "-Xms512m -Xmx512m")
                .withExposedPorts(9200);
        container.start();
    }

    @AfterAll
    static void stopContainer() {
        container.close();
    }

    @DynamicPropertySource
    static void clientProperties(DynamicPropertyRegistry registry) {
        registry.add("tcs.opensearch.uris", () -> container.getHttpHostAddress());
        registry.add("tcs.opensearch.username", () -> "admin");
        registry.add("tcs.opensearch.password", () -> "admin");
        registry.add("tcs.opensearch.insecure", () -> "true");
        registry.add("tcs.opensearch.hostname-verification", () -> "false");
        registry.add("tcs.opensearch.max-connections", () -> "12");
        registry.add("tcs.opensearch.max-connections-per-route", () -> "4");
        registry.add("tcs.opensearch.connection-time-to-live", () -> "10s");
    }

    @Test
    @DisplayName("Клиент выполняет настоящий запрос и имеет один transport с Jackson 3")
    void given_realNode_when_clientUsed_then_singleTransportAndJackson3Mapper() throws IOException {
        assertThat(transport).isInstanceOf(ApacheHttpClient5Transport.class);
        assertThat(client.info().version().number()).isEqualTo("3.10.1");
        assertThat(client.info().version().distribution()).isEqualTo("opensearch");
        assertThat(healthIndicator.health().getStatus().getCode()).isEqualTo("UP");
        assertThat(properties.maxConnections()).isEqualTo(12);
        assertThat(properties.maxConnectionsPerRoute()).isEqualTo(4);
        assertThat(properties.connectionTimeToLive()).isEqualTo(Duration.ofSeconds(10));
        assertThat(context.getBeanNamesForType(OpenSearchClient.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(OpenSearchTransport.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(DataSource.class)).isEmpty();
        assertThat(context.getBeanNamesForType(PlatformTransactionManager.class))
                .isEmpty();
        assertThatThrownBy(() -> new SpringApplication(TestApplication.class)
                        .run("--tcs.opensearch.uris=http://localhost:9200", "--spring.main.web-application-type=none"))
                .hasStackTraceContaining(
                        "tcs.opensearch.username and password are required outside insecure test mode");
    }

    @Test
    @DisplayName("HTTPS требует доверенное хранилище и hostname verification отклоняет чужой сертификат")
    void given_selfSignedWrongHostname_when_hostnameVerificationChanged_then_onlyTrustedMaterialAllowsConnection()
            throws Exception {
        Path trustStore = createTrustStore();
        HttpsServer server = startTlsServer(trustStore);
        int port = server.getAddress().getPort();
        try {
            assertThatThrownBy(() -> new SpringApplication(TestApplication.class)
                            .run(
                                    "--tcs.opensearch.uris=https://localhost:" + port,
                                    "--tcs.opensearch.username=admin",
                                    "--tcs.opensearch.password=admin",
                                    "--spring.main.web-application-type=none"))
                    .hasStackTraceContaining("trustStore and trustStorePassword are required for HTTPS");
            assertThatThrownBy(() -> callTls(port, true, trustStore))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("wronghost");
            int status = callTls(port, false, trustStore);
            assertThat(status).isEqualTo(200);
        } finally {
            server.stop(0);
            Files.deleteIfExists(trustStore);
        }
    }

    private static int callTls(int port, boolean verifyHostname, Path trustStore) throws Exception {
        OpenSearchProperties properties = new OpenSearchProperties(
                List.of("https://localhost:" + port),
                "admin",
                "admin",
                false,
                trustStore.toString(),
                "changeit",
                "JKS",
                verifyHostname,
                Duration.ofSeconds(2),
                Duration.ofSeconds(2),
                Duration.ofSeconds(2),
                4,
                2,
                Duration.ofSeconds(5));
        OpenSearchTransport transport = new OpenSearchClientConfiguration().openSearchTransport(properties);
        try {
            OpenSearchClient client = new OpenSearchClient(transport);
            Response response = client.generic()
                    .execute(Requests.builder().method("GET").endpoint("/").build());
            int status = response.getStatus();
            response.close();
            transport.close();
            return status;
        } catch (Exception exception) {
            transport.close();
            throw exception;
        }
    }

    private static Path createTrustStore() throws IOException, InterruptedException {
        Path path = Files.createTempFile("tcs-opensearch-test", ".jks");
        Files.delete(path);
        Process process = new ProcessBuilder(
                        "keytool",
                        "-genkeypair",
                        "-alias",
                        "test",
                        "-keyalg",
                        "RSA",
                        "-keysize",
                        "2048",
                        "-validity",
                        "1",
                        "-dname",
                        "CN=wronghost",
                        "-keystore",
                        path.toString(),
                        "-storetype",
                        "JKS",
                        "-storepass",
                        "changeit",
                        "-keypass",
                        "changeit")
                .start();
        assertThat(process.waitFor()).isZero();
        return path;
    }

    private static HttpsServer startTlsServer(Path trustStore) throws Exception {
        KeyStore keyStore = KeyStore.getInstance("JKS");
        try (InputStream input = Files.newInputStream(trustStore)) {
            keyStore.load(input, "changeit".toCharArray());
        }
        KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagerFactory.init(keyStore, "changeit".toCharArray());
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(keyManagerFactory.getKeyManagers(), null, null);
        HttpsServer server = HttpsServer.create(new InetSocketAddress("localhost", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(sslContext));
        server.createContext("/", exchange -> {
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server;
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @Import(OpenSearchClientConfiguration.class)
    static class TestApplication {}
}
