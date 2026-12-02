package ru.aasmc.tracing.collector.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.testinfra.TestRoles;

@PersistenceIT
class AttributeKeyRepositoryIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant DAY = Instant.parse("2036-01-01T00:00:00Z");

    private final AttributeKeyRepository keys;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;

    @Autowired
    AttributeKeyRepositoryIT(AttributeKeyRepository keys, SpanBatchWriter writer, PartitionRepository partitions) {
        this.keys = keys;
        this.writer = writer;
        this.partitions = partitions;
    }

    @BeforeEach
    void queryRole() {
        TestRoles.asQuery();
    }

    @AfterEach
    void clearRole() {
        TestRoles.clear();
    }

    @Test
    @DisplayName("видимые ключи — различные проиндексированные ключи по порядку, без непоисковых")
    void given_indexedAndPlainAttributes_when_keysSeen_then_distinctSortedIndexedKeys() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(1)), WIDTH);
        writer.write(aBatch().receivedAt(DAY.plus(Duration.ofMinutes(10)))
                .searchableKeys("keyrepo.alpha", "keyrepo.beta")
                .span(
                        aSpan().traceId(DomainIds.traceId("cc160000000000000000000000000001"))
                                .spanId("cc16000000000001")
                                .start(DAY.plusSeconds(30))
                                .attributes(attributes()
                                        .put("keyrepo.alpha", "one")
                                        .put("keyrepo.beta", "two")
                                        .put("keyrepo.hidden", "not indexed")
                                        .build())
                                .build(),
                        "keys-svc")
                .build());
        TestRoles.asQuery();

        List<String> seen = keys.keysSeen();

        assertThat(seen).contains("keyrepo.alpha", "keyrepo.beta");
        assertThat(seen).doesNotContain("keyrepo.hidden");
        assertThat(seen).isSorted();
        assertThat(seen).doesNotHaveDuplicates();
    }
}
