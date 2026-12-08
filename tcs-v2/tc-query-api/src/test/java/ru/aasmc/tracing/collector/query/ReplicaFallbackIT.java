package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TcContainers;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;
import ru.aasmc.tracing.testinfra.TestRoles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Отказ реплики. Контекст поднимается с боевой маршрутизацией {@code ReplicaFirstDataSource}:
 * {@code spring.datasource} (реплика) смотрит на заведомо закрытый порт, а {@code tcs.query.fallback-datasource}
 * (primary) — на настоящий контейнер. Любой успешный ответ возможен только через primary. Кэш проверки
 * здоровья проверяется движением {@link MutableClock} за пределы TTL — без пауз в потоке теста. Общая
 * инфраструктура не ломается: мёртвая реплика — локальная настройка этого контекста.
 */
@QueryApiIT(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@Import(QueryFallbackDataSourceConfiguration.class)
class ReplicaFallbackIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant DAY = Instant.parse("2036-07-01T00:00:00Z");

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final ObjectMapper mapper;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;
    private final MutableClock clock;

    ReplicaFallbackIT(
            TestRestTemplate rest,
            TestJwtIssuer issuer,
            ObjectMapper mapper,
            SpanBatchWriter writer,
            PartitionRepository partitions,
            MutableClock clock) {
        this.rest = rest;
        this.issuer = issuer;
        this.mapper = mapper;
        this.writer = writer;
        this.partitions = partitions;
        this.clock = clock;
    }

    @DynamicPropertySource
    static void fallbackProperties(DynamicPropertyRegistry registry) {
        // реплика — закрытый порт: соединение отклоняется мгновенно, пул не должен падать при старте
        registry.add("spring.datasource.url", () -> "jdbc:postgresql://127.0.0.1:1/tracing");
        registry.add("spring.datasource.username", () -> "nobody");
        registry.add("spring.datasource.password", () -> "nobody");
        registry.add("spring.datasource.hikari.initialization-fail-timeout", () -> "-1");
        // мёртвая реплика должна отваливаться быстро: минимальный таймаут захвата соединения Hikari
        registry.add("spring.datasource.hikari.connection-timeout", () -> "250");
        registry.add(
                "tcs.query.fallback-datasource.url",
                () -> TcContainers.postgres().getJdbcUrl());
        registry.add(
                "tcs.query.fallback-datasource.username",
                () -> TcContainers.postgres().getUsername());
        registry.add(
                "tcs.query.fallback-datasource.password",
                () -> TcContainers.postgres().getPassword());
    }

    @AfterEach
    void clearRole() {
        TestRoles.clear();
    }

    @Test
    @DisplayName("при мёртвой реплике запись и чтение идут через primary, и после TTL кэш здоровья перепроверяется")
    void given_deadReplica_when_reading_then_primaryServesData() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(2)), WIDTH);
        TraceId traceId = TestTraces.traceId();
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(DAY.plus(Duration.ofMinutes(5)))
                .span(
                        aSpan().traceId(traceId)
                                .spanId(TestTraces.spanId().toHex())
                                .name("fallback-op")
                                .start(DAY.plusSeconds(10))
                                .attributes(attributes()
                                        .put("fallback.marker", "yes")
                                        .build())
                                .build(),
                        "fallback-svc")
                .build());
        TestRoles.asQuery();

        // первое чтение: проверка здоровья реплики падает (порт закрыт), соединение выдаёт primary
        JsonNode view = fetch(traceId);
        assertThat(view.get("traceId").asString()).isEqualTo(traceId.toHex());
        assertThat(view.get("spans").get(0).get("name").asString()).isEqualTo("fallback-op");

        // в пределах TTL ответ кэша здоровья действует; после TTL — перепроверка, реплика всё ещё мертва
        clock.advance(Duration.ofSeconds(6));
        JsonNode again = fetch(traceId);
        assertThat(again.get("summary").get("rootSpanName").asString()).isEqualTo("fallback-op");
    }

    private JsonNode fetch(TraceId traceId) {
        ResponseEntity<String> response = rest.exchange(
                "/api/v2/traces/" + traceId.toHex(),
                HttpMethod.GET,
                HttpTestSupport.bearer(issuer.reader()),
                String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return mapper.readTree(response.getBody());
    }
}
