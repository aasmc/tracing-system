package ru.aasmc.tracing.testinfra;

import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Контейнеры-синглтоны на всю JVM, чтобы все тестовые контексты JVM разделяли один PostgreSQL и один кластер Kafka.
 * Каждый контейнер стартует при первом обращении и живёт до завершения JVM (Ryuk удаляет его). PostgreSQL
 * возвращается только после применения инфраструктурной загрузки и настоящих Liquibase-ченджлогов
 * ({@link LiquibaseMigrations}).
 *
 * <p>Образы берутся из системных свойств {@code tc.image.postgres} и {@code tc.image.kafka}, которые задаёт
 * родительский POM для failsafe; значения по умолчанию ниже используются, когда тест запущен из IDE.
 */
public final class TcContainers {

    public static final String DATABASE = "tracing";
    public static final String DEFAULT_POSTGRES_IMAGE = "postgres:18.7";
    public static final String DEFAULT_KAFKA_IMAGE = "apache/kafka:4.2.2";

    /** Фиксированный (не случайный) идентификатор кластера KRaft, чтобы переиспользуемый контейнер сохранял свою личность между запусками. */
    public static final String TCS_CLUSTER_ID = "xJ82BNEoRzi9yBc7iE4nyg";

    /**
     * Часть конфигурации контейнера, чтобы переиспользуемый контейнер (локальный
     * {@code testcontainers.reuse.enable=true}) никогда не разделялся с другим реактором, запускающим те же
     * образы, например с замороженным реактором v1.
     */
    private static final String REUSE_LABEL = "ru.aasmc.tracing.reactor";

    private static final String REACTOR = "tcs-v2";

    private TcContainers() {}

    /** База данных TCS, мигрированная до текущего ченджлога. Пользователь JDBC — суперпользователь контейнера. */
    public static PostgreSQLContainer postgres() {
        return PostgresHolder.INSTANCE;
    }

    /** Кластер Kafka TCS ({@code otlp-traces} и его DLQ). Автосоздание топиков отключено. */
    public static KafkaContainer kafka() {
        return KafkaHolder.INSTANCE;
    }

    private static final class PostgresHolder {
        static final PostgreSQLContainer INSTANCE = startPostgres();
    }

    private static final class KafkaHolder {
        static final KafkaContainer INSTANCE = startKafka(TCS_CLUSTER_ID);
    }

    @SuppressWarnings("resource") // закрывается Ryuk при завершении JVM
    private static PostgreSQLContainer startPostgres() {
        PostgreSQLContainer container = new PostgreSQLContainer(image("tc.image.postgres", DEFAULT_POSTGRES_IMAGE))
                .withDatabaseName(DATABASE)
                .withSharedMemorySize(1024L * 1024 * 1024)
                .withCommand("postgres", "-c", "max_connections=200")
                .withLabel(REUSE_LABEL, REACTOR)
                .withReuse(true);
        container.start();
        LiquibaseMigrations.applyOnce(container);
        return container;
    }

    @SuppressWarnings("resource") // закрывается Ryuk при завершении JVM
    private static KafkaContainer startKafka(String clusterId) {
        KafkaContainer container = new KafkaContainer(image("tc.image.kafka", DEFAULT_KAFKA_IMAGE))
                // CLUSTER_ID по умолчанию в образе — константа, общая для всех контейнеров, запущенных из него
                .withEnv("CLUSTER_ID", clusterId)
                // топики создаются только администраторами платформы (TCS никогда не создаёт топики, поэтому
                // автосоздание выключено)
                .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false")
                .withLabel(REUSE_LABEL, REACTOR)
                .withReuse(true);
        container.start();
        return container;
    }

    private static DockerImageName image(String property, String defaultImage) {
        return DockerImageName.parse(System.getProperty(property, defaultImage));
    }
}
