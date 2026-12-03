package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestIds;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;
import ru.aasmc.tracing.testinfra.TestRoles;
import tools.jackson.databind.ObjectMapper;

/**
 * Список ключей атрибутов по HTTP и его кэш: в пределах {@code tcs.query.attribute-keys-cache-ttl} ответ
 * приходит из кэша и не знает о свежих ключах, после срока — снова свежий. Время двигает {@link MutableClock}.
 */
@QueryApiIT(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
class AttributeKeysControllerIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant DAY = Instant.parse("2036-05-01T00:00:00Z");

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;
    private final MutableClock clock;
    private final ObjectMapper mapper;

    AttributeKeysControllerIT(
            TestRestTemplate rest,
            TestJwtIssuer issuer,
            SpanBatchWriter writer,
            PartitionRepository partitions,
            MutableClock clock,
            ObjectMapper mapper) {
        this.rest = rest;
        this.issuer = issuer;
        this.writer = writer;
        this.partitions = partitions;
        this.clock = clock;
        this.mapper = mapper;
    }

    @BeforeEach
    void freezeClock() {
        TestRoles.asQuery();
        clock.setInstant(DAY.plus(Duration.ofHours(2)));
    }

    @AfterEach
    void resetClock() {
        TestRoles.clear();
        clock.reset();
    }

    @Test
    @DisplayName("ключи отдаются из кэша до истечения срока и обновляются после него")
    void given_indexedKeys_when_listedAcrossTtl_then_cachedUntilExpiry() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(3)), WIDTH);
        String firstKey = TestIds.name("key-a");
        String secondKey = TestIds.name("key-b");
        seedKey(firstKey, DAY.plus(Duration.ofHours(1)).plusSeconds(10));
        TestRoles.asQuery();

        assertThat(keys()).contains(firstKey);

        TestRoles.asIngester();
        seedKey(secondKey, DAY.plus(Duration.ofHours(1)).plusSeconds(20));
        TestRoles.asQuery();

        // в пределах TTL ответ из кэша: о только что записанном ключе он ещё не знает
        assertThat(keys()).contains(firstKey).doesNotContain(secondKey);

        clock.advance(Duration.ofSeconds(31));
        assertThat(keys()).contains(firstKey, secondKey);
    }

    private List<String> keys() {
        ResponseEntity<String> response = rest.exchange(
                "/api/v2/attribute-keys", HttpMethod.GET, HttpTestSupport.bearer(issuer.reader()), String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<String> keys = new ArrayList<>();
        mapper.readTree(response.getBody()).forEach(key -> keys.add(key.asString()));
        return keys;
    }

    private void seedKey(String key, Instant start) {
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(start.plus(Duration.ofMinutes(5)))
                .searchableKeys(key)
                .span(
                        aSpan().traceId(TestTraces.traceId())
                                .spanId(TestTraces.spanId().toHex())
                                .name("key-op")
                                .start(start)
                                .attributes(attributes().put(key, "v").build())
                                .build(),
                        "keys-svc")
                .build());
    }
}
