package ru.aasmc.tracing.testinfra;

import com.github.dockerjava.api.DockerClient;
import java.util.Map;
import org.opensearch.testcontainers.OpenSearchContainer;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.Network;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Контейнеры-синглтоны на всю JVM: один кластер Kafka и один узел OpenSearch. Каждый контейнер стартует при первом
 * обращении и живёт до завершения JVM (Ryuk удаляет его). PostgreSQL и JDBC-загрузка здесь больше не выполняются.
 *
 * <p>Образы берутся из системных свойств {@code tc.image.kafka} и {@code tc.image.opensearch}, которые задаёт
 * родительский POM для failsafe; значения по умолчанию ниже используются, когда тест запущен из IDE.
 */
public final class TcContainers {

    public static final String DEFAULT_KAFKA_IMAGE = "apache/kafka:4.2.2";
    public static final String DEFAULT_OPENSEARCH_IMAGE = "opensearchproject/opensearch:3.10.1";

    /** Алиас Kafka в общей E2E-сети: по нему Collector и другие контейнеры достают брокер изнутри docker. */
    public static final String KAFKA_NETWORK_ALIAS = "kafka";

    /** Порт дополнительного listener'а Kafka для контейнеров E2E-сети (хостовым тестам он не нужен). */
    public static final int KAFKA_E2E_PORT = 29094;

    /** Фиксированное имя общей docker-сети E2E: стабильно между запусками JVM, как переиспользуемые контейнеры. */
    private static final String E2E_NETWORK_NAME = "tcs-v2-e2e";

    /** Фиксированный идентификатор кластера KRaft, чтобы переиспользуемый контейнер сохранял свою личность. */
    public static final String TCS_CLUSTER_ID = "xJ82BNEoRzi9yBc7iE4nyg";

    /** Метка отделяет контейнеры TCS v2 от других реакторов, запускающих те же образы. */
    private static final String REUSE_LABEL = "ru.aasmc.tracing.reactor";

    private static final String REACTOR = "tcs-v2";

    private TcContainers() {}

    /** Кластер Kafka TCS ({@code otlp-traces} и его DLQ). Автосоздание топиков отключено. */
    public static KafkaContainer kafka() {
        return KafkaHolder.INSTANCE;
    }

    /**
     * Возвращает JVM-singleton OpenSearch для всех тестовых контекстов. Security plugin отключён только в этом
     * тестовом контейнере, а production TLS-контракт клиента не ослабляется.
     */
    public static OpenSearchContainer<?> openSearch() {
        return OpenSearchHolder.INSTANCE;
    }

    /** Общая docker-сеть E2E-контейнеров: Kafka подключена к ней под {@link #KAFKA_NETWORK_ALIAS}. */
    public static Network e2eNetwork() {
        return E2eNetworkHolder.INSTANCE;
    }

    /** Bootstrap-адрес Kafka внутри E2E-сети (для контейнеров вроде OpenTelemetry Collector). */
    public static String kafkaE2eBootstrapServers() {
        return KAFKA_NETWORK_ALIAS + ":" + KAFKA_E2E_PORT;
    }

    private static final class KafkaHolder {
        static final KafkaContainer INSTANCE = startKafka(TCS_CLUSTER_ID);
    }

    private static final class OpenSearchHolder {
        static final OpenSearchContainer<?> INSTANCE = startOpenSearch();
    }

    private static final class E2eNetworkHolder {
        static final Network INSTANCE = createE2eNetwork();
    }

    /** Идемпотентно создаёт общую E2E-сеть и возвращает её как {@link Network} для {@code withNetwork}. */
    private static Network createE2eNetwork() {
        DockerClient docker = DockerClientFactory.instance().client();
        String id = docker.listNetworksCmd().withNameFilter(E2E_NETWORK_NAME).exec().stream()
                .filter(candidate -> E2E_NETWORK_NAME.equals(candidate.getName()))
                .map(com.github.dockerjava.api.model.Network::getId)
                .findFirst()
                .orElseGet(() -> docker.createNetworkCmd()
                        .withName(E2E_NETWORK_NAME)
                        .withLabels(Map.of(REUSE_LABEL, REACTOR))
                        .exec()
                        .getId());
        return new Network() {
            @Override
            public String getId() {
                return id;
            }

            @Override
            public void close() {
                // общая сеть живёт между запусками JVM, как переиспользуемые контейнеры
            }
        };
    }

    @SuppressWarnings("resource") // закрывается Ryuk при завершении JVM
    private static KafkaContainer startKafka(String clusterId) {
        KafkaContainer container = new KafkaContainer(image("tc.image.kafka", DEFAULT_KAFKA_IMAGE))
                .withEnv("CLUSTER_ID", clusterId)
                .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false")
                .withNetwork(e2eNetwork())
                .withListener(KAFKA_NETWORK_ALIAS + ":" + KAFKA_E2E_PORT)
                .withLabel(REUSE_LABEL, REACTOR)
                .withReuse(true);
        container.start();
        KafkaTopicsFixture.forBootstrapServers(container.getBootstrapServers()).createStandardTopics();
        return container;
    }

    /** Создаёт одноузловой контейнер с 512 MiB heap и уникальной reuse-меткой реактора. */
    @SuppressWarnings("resource") // закрывается Ryuk при завершении JVM
    private static OpenSearchContainer<?> startOpenSearch() {
        OpenSearchContainer<?> container = new OpenSearchContainer<>(
                        image("tc.image.opensearch", DEFAULT_OPENSEARCH_IMAGE))
                .withEnv("discovery.type", "single-node")
                .withEnv("DISABLE_SECURITY_PLUGIN", "true")
                .withEnv("DISABLE_INSTALL_DEMO_CONFIG", "true")
                .withEnv("OPENSEARCH_JAVA_OPTS", "-Xms512m -Xmx512m")
                .withExposedPorts(9200)
                .withLabel(REUSE_LABEL, REACTOR)
                .withReuse(true);
        container.start();
        return container;
    }

    private static DockerImageName image(String property, String defaultImage) {
        return DockerImageName.parse(System.getProperty(property, defaultImage));
    }
}
