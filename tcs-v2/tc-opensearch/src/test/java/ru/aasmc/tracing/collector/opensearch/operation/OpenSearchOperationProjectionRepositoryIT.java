package ru.aasmc.tracing.collector.opensearch.operation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.generic.OpenSearchGenericClient;
import org.opensearch.client.opensearch.generic.Request;
import org.opensearch.client.opensearch.generic.Response;
import org.opensearch.client.transport.OpenSearchTransport;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperation;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperationDefinition;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadata;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.persistence.ProjectionCheckpoint;
import ru.aasmc.tracing.collector.persistence.StoredOperation;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.OpenSearchProbe;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;
import tools.jackson.databind.JsonNode;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchOperationProjectionRepositoryIT {

    private static final String PREFIX = "tc-test-os-projection";
    private static final String DEFINITION = "projection.login";
    private static final Instant NOW = Instant.parse("2043-01-01T00:00:00Z");
    private static final TraceId FIRST = TraceId.parse("00000000000000000000000000000001");
    private static final TraceId SECOND = TraceId.parse("00000000000000000000000000000002");

    private final OpenSearchClient client;
    private final OpenSearchTransport transport;
    private final OpenSearchProbe probe;
    private final MutableClock clock = new MutableClock(NOW);
    private final Map<TraceId, TraceSummary> summaries = new HashMap<>();
    private final Map<TraceId, ImportantTraceMetadata> important = new HashMap<>();
    private final BusinessOperationDefinition definition =
            new BusinessOperationDefinition(DEFINITION, "Projection", List.of("session_id"));
    private OpenSearchLeaseRepository leases;
    private OpenSearchOperationProjectionRepository repository;

    OpenSearchOperationProjectionRepositoryIT(OpenSearchClient client, OpenSearchTransport transport) {
        this.client = client;
        this.transport = transport;
        probe = new OpenSearchProbe(client);
    }

    @BeforeEach
    void setUp() throws IOException {
        probe.reset(PREFIX);
        clock.setInstant(NOW);
        summaries.clear();
        important.clear();
        new OpenSearchSchemaProvisioner(client, PREFIX, Clock.fixed(NOW, ZoneOffset.UTC)).provision();
        leases = new OpenSearchLeaseRepository(client, PREFIX);
        repository = repository("owner-a");
        assertThat(repository.tryLock("all-definitions")).isTrue();
    }

    @AfterEach
    void cleanUp() throws IOException {
        probe.reset(PREFIX);
    }

    @Test
    @DisplayName("merge выбирает min UUID, читатели разрешают tombstone chain, replay идемпотентен")
    void mergeChainAndReplay() throws IOException {
        Correlation first = correlation(FIRST, "session-a", NOW, 1);
        Correlation second = correlation(SECOND, "session-b", NOW.plusSeconds(1), 2);
        summary(FIRST, NOW, 0);
        summary(SECOND, NOW.plusSeconds(1), 0);
        repository.project(operation(List.of(FIRST), List.of(first), false), FIRST, NOW);
        repository.project(operation(List.of(SECOND), List.of(second), false), SECOND, NOW);
        UUID firstId = repository
                .findByCorrelation(DEFINITION, first.keyValue())
                .orElseThrow()
                .id();
        UUID secondId = repository
                .findByCorrelation(DEFINITION, second.keyValue())
                .orElseThrow()
                .id();
        UUID winner = firstId.compareTo(secondId) < 0 ? firstId : secondId;
        UUID loser = winner.equals(firstId) ? secondId : firstId;

        assertThat(repository.project(operation(List.of(FIRST, SECOND), List.of(first, second), false), FIRST, NOW))
                .isOne();
        StoredOperation merged =
                repository.findByCorrelation(DEFINITION, first.keyValue()).orElseThrow();
        assertThat(merged.id()).isEqualTo(winner);
        assertThat(merged.memberIds()).containsExactlyInAnyOrder(FIRST, SECOND);
        assertThat(merged.primaryValues()).containsExactly("session-a", "session-b");
        assertThat(repository.findByTrace(FIRST)).containsExactly(merged);
        assertThat(repository.findByTrace(SECOND)).containsExactly(merged);
        assertThat(repository.project(operation(List.of(FIRST, SECOND), List.of(first, second), false), FIRST, NOW))
                .isZero();
        assertThat(tombstone(loser)).isEqualTo(winner.toString());

        TraceId third = triggerWithSmallerOperationId(winner);
        Correlation thirdCorrelation = correlation(third, "session-c", NOW.plusSeconds(2), 3);
        summary(third, NOW.plusSeconds(2), 1);
        repository.project(operation(List.of(third), List.of(thirdCorrelation), false), third, NOW);
        UUID thirdId = repository
                .findByCorrelation(DEFINITION, thirdCorrelation.keyValue())
                .orElseThrow()
                .id();
        assertThat(thirdId).isLessThan(winner);

        repository.project(
                operation(List.of(FIRST, SECOND, third), List.of(first, second, thirdCorrelation), false), third, NOW);

        StoredOperation chained =
                repository.findByCorrelation(DEFINITION, second.keyValue()).orElseThrow();
        assertThat(chained.id()).isEqualTo(thirdId);
        assertThat(chained.memberIds()).containsExactlyInAnyOrder(FIRST, SECOND, third);
        assertThat(chained.primaryValues()).containsExactly("session-a", "session-b", "session-c");
        assertThat(chained.hasErrors()).isTrue();
        assertThat(tombstone(winner)).isEqualTo(thirdId.toString());
        assertThat(tombstone(loser)).isEqualTo(winner.toString());
    }

    @Test
    @DisplayName("409 на winner повторяет merge, чтение до loser tombstone дедуплицирует winner")
    void casConflictRetryAndReadDuringMerge() {
        Correlation first = correlation(FIRST, "session-a", NOW, 1);
        Correlation second = correlation(SECOND, "session-b", NOW.plusSeconds(1), 2);
        summary(FIRST, NOW, 0);
        summary(SECOND, NOW.plusSeconds(1), 0);
        repository.project(operation(List.of(FIRST), List.of(first), false), FIRST, NOW);
        repository.project(operation(List.of(SECOND), List.of(second), false), SECOND, NOW);
        UUID firstId = repository
                .findByCorrelation(DEFINITION, first.keyValue())
                .orElseThrow()
                .id();
        UUID secondId = repository
                .findByCorrelation(DEFINITION, second.keyValue())
                .orElseThrow()
                .id();
        UUID winner = firstId.compareTo(secondId) < 0 ? firstId : secondId;
        ConflictingOperationClient conflicting = new ConflictingOperationClient(transport, client);
        OpenSearchOperationProjectionRepository retryRepository = repository("owner-a", conflicting);
        assertThat(retryRepository.tryLock("all-definitions")).isTrue();
        conflicting.onFirstLoser(() -> assertThat(retryRepository.findByCorrelation(DEFINITION, first.keyValue()))
                .hasValueSatisfying(operation -> assertThat(operation.id()).isEqualTo(winner)));

        assertThat(retryRepository.project(
                        operation(List.of(FIRST, SECOND), List.of(first, second), false), FIRST, NOW))
                .isOne();
        assertThat(conflicting.operationWrites()).isGreaterThanOrEqualTo(3);
        assertThat(retryRepository.findByCorrelation(DEFINITION, second.keyValue()))
                .hasValueSatisfying(operation -> assertThat(operation.id()).isEqualTo(winner));
    }

    @Test
    @DisplayName("старый fencing owner не пишет после takeover, reset удаляет старую generation")
    void fencingAndGenerationReset() {
        Correlation first = correlation(FIRST, "session-a", NOW, 1);
        summary(FIRST, NOW, 0);
        repository.project(operation(List.of(FIRST), List.of(first), false), FIRST, NOW);
        repository.saveCheckpoint(new ProjectionCheckpoint(DEFINITION, "fingerprint-a", null, null, NOW));
        clock.setInstant(NOW.plusSeconds(10));
        OpenSearchOperationProjectionRepository newOwner = repository("owner-b");
        assertThat(newOwner.tryLock("all-definitions")).isTrue();

        assertThatThrownBy(() -> repository.saveCheckpoint(
                        new ProjectionCheckpoint(DEFINITION, "stale", null, null, clock.instant())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("lease lost");
        assertThatThrownBy(() ->
                        repository.project(operation(List.of(FIRST), List.of(first), false), FIRST, clock.instant()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("lease lost");

        newOwner.resetProjection(DEFINITION, "fingerprint-b", clock.instant());
        assertThat(newOwner.findByCorrelation(DEFINITION, first.keyValue())).isEmpty();
        assertThat(newOwner.checkpoint(DEFINITION)).hasValueSatisfying(checkpoint -> {
            assertThat(checkpoint.fingerprint()).isEqualTo("fingerprint-b");
            assertThat(checkpoint.lastTraceId()).isNull();
        });
    }

    @Test
    @DisplayName("important operation живёт до registry expiry, tombstone удаляется только после grace")
    void importantCleanupAndTombstoneGrace() throws IOException {
        Correlation first = correlation(FIRST, "session-a", NOW, 1);
        Correlation second = correlation(SECOND, "session-b", NOW.plusSeconds(1), 2);
        summary(FIRST, NOW, 0);
        summary(SECOND, NOW.plusSeconds(1), 0);
        important.put(FIRST, new ImportantTraceMetadata(NOW.plusSeconds(30), List.of()));
        repository.project(operation(List.of(FIRST), List.of(first), false), FIRST, NOW);
        repository.project(operation(List.of(SECOND), List.of(second), false), SECOND, NOW);
        repository.project(operation(List.of(FIRST, SECOND), List.of(first, second), false), FIRST, NOW);

        assertThat(repository.cleanup(NOW.plusSeconds(10), Duration.ofHours(1))).isZero();
        assertThat(repository.findByCorrelation(DEFINITION, first.keyValue())).isPresent();
        assertThat(documentCount()).isEqualTo(2);

        assertThat(repository.cleanup(NOW.plusSeconds(31), Duration.ofHours(1))).isEqualTo(1);
        assertThat(repository.findByCorrelation(DEFINITION, first.keyValue())).isEmpty();
        assertThat(repository.cleanup(NOW.plusSeconds(70), Duration.ofHours(1))).isOne();
        assertThat(documentCount()).isZero();
    }

    private OpenSearchOperationProjectionRepository repository(String owner) {
        return repository(owner, client);
    }

    private OpenSearchOperationProjectionRepository repository(String owner, OpenSearchClient customClient) {
        return new OpenSearchOperationProjectionRepository(
                customClient,
                new OpenSearchQueryExecutor(client, Duration.ofSeconds(5), 2),
                new MapSummaries(),
                new MapImportant(),
                leases,
                PREFIX,
                owner,
                clock,
                Duration.ofSeconds(5),
                Duration.ofMinutes(1));
    }

    private BusinessOperation operation(List<TraceId> traces, List<Correlation> correlations, boolean truncated) {
        return new BusinessOperation(definition, new TreeSet<>(traces), correlations, truncated);
    }

    private void summary(TraceId traceId, Instant start, int errors) {
        summaries.put(
                traceId,
                new TraceSummary(
                        traceId,
                        "service",
                        "root",
                        true,
                        start,
                        start.plusMillis(1),
                        1,
                        errors,
                        new TreeSet<>(List.of("service"))));
    }

    private static Correlation correlation(TraceId traceId, String value, Instant start, long spanId) {
        return new Correlation(traceId, new SpanId(spanId), "session_id", value, start);
    }

    private static TraceId triggerWithSmallerOperationId(UUID winner) {
        for (long value = 100; value < 1_000; value++) {
            TraceId candidate = TraceId.parse("%032x".formatted(value));
            UUID id = UUID.nameUUIDFromBytes((DEFINITION + ":" + candidate.toHex()).getBytes(StandardCharsets.UTF_8));
            if (id.compareTo(winner) < 0) {
                return candidate;
            }
        }
        throw new AssertionError("cannot find smaller deterministic operation ID");
    }

    private String tombstone(UUID id) throws IOException {
        JsonNode source = client.get(
                        get -> get.index(PREFIX + "-operation-v1")
                                .id(id.toString())
                                .realtime(true),
                        JsonNode.class)
                .source();
        return source.get("merged_into").stringValue();
    }

    private long documentCount() throws IOException {
        return client.search(
                        search -> search.index(PREFIX + "-operation-v1")
                                .size(0)
                                .trackTotalHits(total -> total.enabled(true)),
                        JsonNode.class)
                .hits()
                .total()
                .value();
    }

    private static final class ConflictingOperationClient extends OpenSearchClient {
        private final OpenSearchTransport transport;
        private final OpenSearchGenericClient delegate;
        private final AtomicInteger operationWrites = new AtomicInteger();
        private Runnable firstLoser = () -> {};

        private ConflictingOperationClient(OpenSearchTransport transport, OpenSearchClient client) {
            super(transport);
            this.transport = transport;
            delegate = client.generic();
        }

        private void onFirstLoser(Runnable action) {
            firstLoser = action;
        }

        private int operationWrites() {
            return operationWrites.get();
        }

        @Override
        public OpenSearchGenericClient generic() {
            return new OpenSearchGenericClient(transport) {
                @Override
                public Response execute(Request request) throws IOException {
                    if (request.getMethod().equals("PUT")
                            && request.getEndpoint().startsWith("/" + PREFIX + "-operation-v1/_doc/")) {
                        int write = operationWrites.incrementAndGet();
                        if (write == 1) {
                            Response conflict = mock(Response.class);
                            when(conflict.getStatus()).thenReturn(409);
                            when(conflict.getBody()).thenReturn(Optional.empty());
                            return conflict;
                        }
                        if (write == 3) {
                            firstLoser.run();
                        }
                    }
                    return delegate.execute(request);
                }
            };
        }
    }

    private final class MapSummaries implements TraceSummaryRepository {
        @Override
        public List<TraceSummary> summaries(Collection<TraceId> traceIds) {
            return traceIds.stream()
                    .map(summaries::get)
                    .filter(java.util.Objects::nonNull)
                    .toList();
        }
    }

    private final class MapImportant implements ImportantTraceMetadataRepository {
        @Override
        public Optional<ImportantTraceMetadata> findUnexpired(TraceId traceId, Instant now) {
            return Optional.ofNullable(important.get(traceId))
                    .filter(metadata -> metadata.expiresAt().isAfter(now));
        }

        @Override
        public Map<TraceId, ImportantTraceMetadata> unexpired(Collection<TraceId> traceIds, Instant now) {
            Map<TraceId, ImportantTraceMetadata> result = new HashMap<>();
            traceIds.forEach(
                    traceId -> findUnexpired(traceId, now).ifPresent(metadata -> result.put(traceId, metadata)));
            return result;
        }
    }
}
