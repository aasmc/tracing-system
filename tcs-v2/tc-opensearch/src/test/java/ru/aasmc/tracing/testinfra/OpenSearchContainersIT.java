package ru.aasmc.tracing.testinfra.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.Refresh;
import org.opensearch.client.opensearch.core.CreatePitResponse;
import org.opensearch.client.opensearch.generic.Requests;
import org.opensearch.client.transport.OpenSearchTransport;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.testinfra.OpenSearchProbe;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcContainers;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;

@TcIntegrationTest
@ContextConfiguration(initializers = OpenSearchTestContextInitializer.class)
class OpenSearchContainersIT {

    private static final String OWNER = "tc-test-infra-main";
    private static final String OTHER_OWNER = "tc-test-infra-other";
    private static final List<String> OWNERS = List.of(OWNER, OTHER_OWNER);
    private static final String INDEX = OWNER + "-data";
    private static final String ALIAS = OWNER + "-read";
    private static final String TEMPLATE = OWNER + "-span-v1";

    private final OpenSearchClient client;
    private final OpenSearchProbe probe;
    private final ApplicationContext context;

    OpenSearchContainersIT(OpenSearchClient client, ApplicationContext context) {
        this.client = client;
        this.context = context;
        this.probe = new OpenSearchProbe(client);
    }

    @BeforeEach
    void reset() throws IOException {
        cleanupOwners();
    }

    @AfterEach
    void cleanup() throws IOException {
        cleanupOwners();
    }

    @Test
    @DisplayName("Singleton запускает OpenSearch 3.10.1 и контекст имеет один явный client/transport")
    void given_sharedContainer_when_clientCalled_then_realVersionAndSingleBeans() throws IOException {
        assertThat(TcContainers.openSearch()).isSameAs(TcContainers.openSearch());
        assertThat(client.info().version().number()).isEqualTo("3.10.1");
        assertThat(context.getBeanNamesForType(OpenSearchClient.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(OpenSearchTransport.class)).hasSize(1);
    }

    @Test
    @DisplayName("Probe выполняет get/count/search/PIT и повторный reset удаляет только ресурсы владельца")
    void given_testAndForeignFixtures_when_probeUsedTwice_then_onlyOwnedResourcesAreReset() throws IOException {
        createFixture(OWNER);
        client.index(i ->
                i.index(INDEX).id("one").document(Map.of("value", "visible")).refresh(Refresh.True));
        client.indices().create(c -> c.index("infra-probe-keep"));

        assertThat(probe.get(INDEX, "one").found()).isTrue();
        assertThat(probe.count(INDEX)).isEqualTo(1);
        assertThat(probe.search(INDEX).hits().total().value()).isEqualTo(1);
        assertThat(probe.aliasExists(INDEX, ALIAS)).isTrue();
        assertThat(probe.aliases(ALIAS).get(INDEX).aliases()).containsKey(ALIAS);
        assertThat(probe.getMapping(INDEX)).isNotNull();
        assertThat(probe.templateExists(TEMPLATE)).isTrue();
        assertThat(probe.pendingTasks()).isNotNull();
        CreatePitResponse pit = probe.createPit(ALIAS);
        assertThat(probe.allPits().pits()).anyMatch(item -> item.pitId().equals(pit.pitId()));
        probe.deletePit(pit.pitId());
        assertThat(probe.allPits().pits()).noneMatch(item -> item.pitId().equals(pit.pitId()));

        probe.reset(OWNER);
        probe.reset(OWNER);

        assertThat(probe.indexExists(INDEX)).isFalse();
        assertThat(probe.templateExists(TEMPLATE)).isFalse();
        assertThat(probe.indexExists("infra-probe-keep")).isTrue();
        client.indices().delete(d -> d.index("infra-probe-keep"));
    }

    @Test
    @DisplayName("Параллельный reset одного owner сохраняет indices, templates и aliases другого owner")
    void given_twoConcurrentOwners_when_oneIsReset_then_otherResourcesSurvive() throws Exception {
        assertThatThrownBy(() -> probe.reset("tc-test-*"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("concrete tc-test owner");
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch created = new CountDownLatch(2);
        try {
            Future<?> other = executor.submit(() -> {
                createFixture(OTHER_OWNER);
                created.countDown();
                created.await();
                assertFixtureExists(OTHER_OWNER);
                return null;
            });
            createFixture(OWNER);
            created.countDown();
            created.await();

            probe.reset(OWNER);
            other.get(30, TimeUnit.SECONDS);

            assertFixtureExists(OTHER_OWNER);
            assertThat(probe.indexExists(INDEX)).isFalse();
            assertThat(probe.templateExists(TEMPLATE)).isFalse();
        } finally {
            executor.shutdownNow();
        }
    }

    private void createFixture(String owner) throws IOException {
        String index = owner + "-data";
        String alias = owner + "-read";
        String template = owner + "-span-v1";
        client.generic()
                .execute(Requests.builder()
                        .method("PUT")
                        .endpoint("/_index_template/" + template)
                        .json("{\"index_patterns\":[\"" + owner + "-*\"],\"template\":{\"settings\":{"
                                + "\"number_of_shards\":1,\"number_of_replicas\":0}}}")
                        .build())
                .close();
        client.indices().create(c -> c.index(index).aliases(alias, a -> a));
    }

    private void assertFixtureExists(String owner) throws IOException {
        String index = owner + "-data";
        String alias = owner + "-read";
        assertThat(probe.indexExists(index)).isTrue();
        assertThat(probe.templateExists(owner + "-span-v1")).isTrue();
        assertThat(probe.aliasExists(index, alias)).isTrue();
    }

    private void cleanupOwners() throws IOException {
        for (String owner : OWNERS) {
            probe.reset(owner);
        }
        client.indices().delete(d -> d.index("infra-probe-keep").ignoreUnavailable(true));
    }
}
