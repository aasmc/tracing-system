package ru.aasmc.tracing.collector.opensearch.operation;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.Hit;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperation;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.DefinitionFingerprint;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository.Lease;
import ru.aasmc.tracing.collector.opensearch.operation.OperationDocument.Member;
import ru.aasmc.tracing.collector.opensearch.operation.OperationDocument.StoredCorrelation;
import ru.aasmc.tracing.collector.opensearch.operation.OperationDocumentStore.Snapshot;
import ru.aasmc.tracing.collector.opensearch.operation.OperationHttpClient.HttpResult;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueries;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadata;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.persistence.OperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.ProjectionCheckpoint;
import ru.aasmc.tracing.collector.persistence.StoredOperation;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Operation projection с Java merge, минимальным UUID winner, CAS tombstones и fencing при каждой записи. Читатели
 * разрешают цепочки mergedInto и дедуплицируют winner. Conflict не считается успехом: affected documents перечитываются
 * ограниченно, winner и все losers повторно сливаются идемпотентно. JDBC transaction и REPEATABLE READ не требуются.
 */
public final class OpenSearchOperationProjectionRepository implements OperationProjectionRepository {

    private static final int MAX_ATTEMPTS = 5;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final OperationHttpClient http;
    private final OperationDocumentStore operations;
    private final OpenSearchQueryExecutor executor;
    private final TraceSummaryRepository summaries;
    private final ImportantTraceMetadataRepository importantMetadata;
    private final OpenSearchLeaseRepository leases;
    private final String checkpointIndex;
    private final String prefix;
    private final String owner;
    private final Clock clock;
    private final Duration leaseDuration;
    private final Duration tombstoneGrace;
    private volatile @Nullable Lease currentLease;

    /** Создаёт projection с общим lease и явными ограничениями lease/tombstone grace. */
    public OpenSearchOperationProjectionRepository(
            OpenSearchClient client,
            OpenSearchQueryExecutor executor,
            TraceSummaryRepository summaries,
            ImportantTraceMetadataRepository importantMetadata,
            OpenSearchLeaseRepository leases,
            String prefix,
            String owner,
            Clock clock,
            Duration leaseDuration,
            Duration tombstoneGrace) {
        if (leaseDuration.isZero() || leaseDuration.isNegative() || tombstoneGrace.isNegative()) {
            throw new IllegalArgumentException("Projection lease must be positive and tombstone grace non-negative");
        }
        http = new OperationHttpClient(client);
        operations = new OperationDocumentStore(client, executor, prefix);
        this.executor = executor;
        this.summaries = summaries;
        this.importantMetadata = importantMetadata;
        this.leases = leases;
        checkpointIndex = prefix + "-operation-checkpoint-v1";
        this.prefix = prefix;
        this.owner = owner;
        this.clock = clock;
        this.leaseDuration = leaseDuration;
        this.tombstoneGrace = tombstoneGrace;
    }

    /** Захватывает/продлевает projection lease; конкурирующий активный owner получает false без записи. */
    @Override
    public boolean tryLock(String definitionName) {
        String leaseName = definitionName.equals("all-definitions")
                ? OpenSearchOperationWorkRequestRepository.PROJECTION_LEASE_NAME
                : OpenSearchOperationWorkRequestRepository.PROJECTION_LEASE_NAME + ":" + definitionName;
        Optional<Lease> acquired = leases.acquire(leaseName, owner, clock.instant(), leaseDuration);
        currentLease = acquired.orElse(null);
        return acquired.isPresent();
    }

    /** Читает диагностический checkpoint; pending queue никогда не ограничивается его high-water полями. */
    @Override
    public Optional<ProjectionCheckpoint> checkpoint(String definitionName) {
        return checkpointData(definitionName).map(data -> data.checkpoint);
    }

    /** Создаёт/обновляет checkpoint с текущим generation и fencing token. */
    @Override
    public void createCheckpoint(ProjectionCheckpoint checkpoint) {
        saveCheckpoint(checkpoint);
    }

    /** Сначала выделяет новую generation, затем bounded удаляет старые documents; requeue выполняет OperationProjector. */
    @Override
    public void resetProjection(String definitionName, String fingerprint, Instant now) {
        ensureLease(definitionName);
        Lease lease = requireLease();
        CheckpointData current = checkpointData(definitionName).orElse(null);
        long generation = current == null ? 1 : current.generation + 1;
        ProjectionCheckpoint checkpoint = new ProjectionCheckpoint(definitionName, fingerprint, null, null, now);
        writeCheckpoint(checkpoint, generation, lease);
        List<Snapshot> old = operations.scan(definitionName);
        for (Snapshot document : old) {
            if (document.document().generation() < generation) {
                leases.validate(lease, clock.instant());
                operations.delete(document);
            }
        }
    }

    /** CAS checkpoint сохраняет generation и запрещает старому owner перезаписать более новый fencing token. */
    @Override
    public void saveCheckpoint(ProjectionCheckpoint checkpoint) {
        ensureLease("all-definitions");
        Lease lease = requireLease();
        long generation = checkpointData(checkpoint.definitionName())
                .map(data -> data.generation)
                .orElse(1L);
        writeCheckpoint(checkpoint, generation, lease);
    }

    /** Сливает affected operations в min UUID и превращает остальные в tombstones после успешного winner CAS. */
    @Override
    public int project(BusinessOperation operation, TraceId trigger, Instant now) {
        if (operation.isEmpty()) {
            return 0;
        }
        ensureLease("all-definitions");
        Map<TraceId, TraceSummary> current = new HashMap<>();
        summaries.summaries(operation.traces()).forEach(summary -> current.put(summary.traceId(), summary));
        if (current.isEmpty()) {
            return 0;
        }
        Map<TraceId, ImportantTraceMetadata> important = importantMetadata.unexpired(current.keySet(), now);
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Lease lease = requireLease();
            long generation = checkpointData(operation.definition().name())
                    .map(data -> data.generation)
                    .orElse(1L);
            List<Snapshot> all = operations.scan(operation.definition().name());
            Map<UUID, Snapshot> byId = new HashMap<>();
            all.forEach(document -> byId.put(document.document().id(), document));
            List<Snapshot> affected = affected(all, byId, operation, trigger, generation);
            UUID winnerId = affected.stream()
                    .map(document -> document.document().id())
                    .min(Comparator.naturalOrder())
                    .orElseGet(() -> operationId(operation, trigger));
            Snapshot winner = affected.stream()
                    .filter(document -> document.document().id().equals(winnerId))
                    .findFirst()
                    .orElse(null);
            OperationDocument merged = merge(operation, affected, winnerId, current, important, generation, now, lease);
            if (winner != null) {
                requireWritableToken(winner.document(), lease);
            }
            leases.validate(lease, clock.instant());
            if (!operations.put(winner, merged)) {
                continue;
            }
            List<Snapshot> losers = affected.stream()
                    .filter(document -> !document.document().id().equals(winnerId))
                    .sorted(Comparator.comparing(document -> document.document().id()))
                    .toList();
            boolean conflict = false;
            for (Snapshot loser : losers) {
                requireWritableToken(loser.document(), lease);
                leases.validate(lease, clock.instant());
                if (!operations.put(loser, loser.document().tombstone(winnerId, now, lease.fencingToken()))) {
                    conflict = true;
                    break;
                }
            }
            if (conflict) {
                continue;
            }
            return losers.size();
        }
        throw new IllegalStateException("Operation projection merge kept conflicting: "
                + operation.definition().name());
    }

    /** Возвращает live winner по correlation; промежуточные tombstones не создают duplicate response. */
    @Override
    public Optional<StoredOperation> findByCorrelation(String definitionName, KeyValue start) {
        return operations.resolve(operations.scan(definitionName)).stream()
                .map(Snapshot::document)
                .filter(document -> document.correlations().stream()
                        .anyMatch(correlation -> correlation.key().equals(start.key())
                                && correlation.value().equals(start.value())))
                .min(Comparator.comparing(OperationDocument::id))
                .map(OperationDocument::stored);
    }

    /** Возвращает операции trace по definition,id после разрешения tombstone chains. */
    @Override
    public List<StoredOperation> findByTrace(TraceId traceId) {
        return operations.resolve(operations.scan(null)).stream()
                .map(Snapshot::document)
                .filter(document -> document.members().stream()
                        .anyMatch(member -> member.traceId().equals(traceId)))
                .sorted(Comparator.comparing(OperationDocument::definitionName).thenComparing(OperationDocument::id))
                .map(OperationDocument::stored)
                .toList();
    }

    /** Обновляет important flags CAS только для live registry; expiry candidate остаётся подсказкой, не доказательством. */
    @Override
    public void refreshImportantFlags(Instant now) {
        ensureLease("all-definitions");
        Lease lease = requireLease();
        for (Snapshot snapshot : operations.resolve(operations.scan(null))) {
            OperationDocument document = snapshot.document();
            List<TraceId> candidates = document.members().stream()
                    .filter(member -> !member.isImportant())
                    .map(Member::traceId)
                    .toList();
            if (candidates.isEmpty()) {
                continue;
            }
            Map<TraceId, ImportantTraceMetadata> live = importantMetadata.unexpired(candidates, now);
            if (live.isEmpty()) {
                continue;
            }
            List<Member> members = document.members().stream()
                    .map(member -> live.containsKey(member.traceId())
                            ? new Member(member.traceId(), member.traceStartedAt(), member.hasErrors(), true)
                            : member)
                    .toList();
            Instant expiry = live.values().stream()
                    .map(ImportantTraceMetadata::expiresAt)
                    .max(Comparator.naturalOrder())
                    .orElseThrow();
            OperationDocument updated = new OperationDocument(
                    document.id(),
                    document.definitionName(),
                    document.definitionFingerprint(),
                    document.generation(),
                    document.primaryValues(),
                    document.startedAt(),
                    document.endedAt(),
                    document.hasErrors(),
                    document.truncated(),
                    document.partial(),
                    now,
                    document.importantExpiresAt() == null
                            ? expiry
                            : document.importantExpiresAt().isAfter(expiry) ? document.importantExpiresAt() : expiry,
                    null,
                    lease.fencingToken(),
                    members,
                    document.correlations());
            requireWritableToken(document, lease);
            leases.validate(lease, clock.instant());
            operations.put(snapshot, updated);
        }
    }

    /** Удаляет expired ordinary/important и старые tombstones только после reader grace; каждый delete fenced CAS. */
    @Override
    public int cleanup(Instant now, Duration ordinaryRetention) {
        ensureLease("all-definitions");
        Lease lease = requireLease();
        int deleted = 0;
        Instant ordinaryCutoff = now.minus(ordinaryRetention);
        Instant tombstoneCutoff = now.minus(tombstoneGrace);
        for (Snapshot snapshot : operations.scan(null)) {
            OperationDocument document = snapshot.document();
            boolean remove = false;
            if (document.mergedInto() != null) {
                remove = document.updatedAt().isBefore(tombstoneCutoff);
            } else {
                boolean flagged = document.members().stream().anyMatch(Member::isImportant);
                if (flagged) {
                    remove = importantMetadata
                            .unexpired(
                                    document.members().stream()
                                            .map(Member::traceId)
                                            .toList(),
                                    now)
                            .isEmpty();
                } else {
                    remove = document.updatedAt().isBefore(ordinaryCutoff);
                }
            }
            if (remove) {
                leases.validate(lease, clock.instant());
                if (operations.delete(snapshot)) {
                    deleted++;
                }
            }
        }
        return deleted;
    }

    /** Находит последний ordinary receivedAt definition keys в retained aliases без JDBC trace_attribute. */
    @Override
    public Optional<Instant> latestReceivedAt(List<String> definitionKeys) {
        if (definitionKeys.isEmpty()) {
            return Optional.empty();
        }
        try (OpenSearchReadSession session = executor.open(OpenSearchQueries.alias(prefix, "attribute"))) {
            Query filter = Query.of(query -> query.bool(bool -> bool.filter(List.of(
                    OpenSearchQueries.family(prefix, "attribute"),
                    Query.of(q -> q.terms(terms -> terms.field("key")
                            .terms(values -> values.value(definitionKeys.stream()
                                    .distinct()
                                    .sorted()
                                    .map(FieldValue::of)
                                    .toList()))))))));
            SearchRequest.Builder request = new SearchRequest.Builder()
                    .size(1)
                    .query(filter)
                    .sort(sort -> sort.field(field -> field.field("received_at").order(SortOrder.Desc)));
            SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
            return response.hits().hits().stream()
                    .findFirst()
                    .map(Hit::source)
                    .map(source -> Instant.parse(source.get("received_at").stringValue()));
        }
    }

    /** Возвращает live operations для exact analytics в service-owned PIT с необязательным startedAt window. */
    public List<StoredOperation> forAnalytics(
            OpenSearchReadSession session,
            @Nullable Instant from,
            @Nullable Instant to,
            @Nullable String definitionName) {
        return forImportantOperations(session, from, to, definitionName).stream()
                .map(OperationDocument::stored)
                .toList();
    }

    /** Возвращает полные live documents important/analytics readers без tombstone duplicates. */
    List<OperationDocument> forImportantOperations(
            OpenSearchReadSession session,
            @Nullable Instant from,
            @Nullable Instant to,
            @Nullable String definitionName) {
        return operations.resolve(operations.scan(session, definitionName)).stream()
                .map(Snapshot::document)
                .filter(document -> from == null || !document.startedAt().isBefore(from))
                .filter(document -> to == null || document.startedAt().isBefore(to))
                .sorted(Comparator.comparing(OperationDocument::startedAt).thenComparing(OperationDocument::id))
                .toList();
    }

    private List<Snapshot> affected(
            List<Snapshot> all,
            Map<UUID, Snapshot> byId,
            BusinessOperation operation,
            TraceId trigger,
            long generation) {
        List<KeyValue> values = operation.correlations().stream()
                .map(Correlation::keyValue)
                .distinct()
                .toList();
        Map<UUID, Snapshot> affected = new LinkedHashMap<>();
        for (Snapshot candidate : all) {
            Snapshot resolved = operations.resolveOne(candidate, byId);
            if (resolved == null || resolved.document().generation() != generation) {
                continue;
            }
            OperationDocument document = resolved.document();
            boolean triggerMember = document.members().stream()
                    .anyMatch(member -> member.traceId().equals(trigger));
            boolean correlated = document.correlations().stream()
                    .anyMatch(correlation -> values.contains(new KeyValue(correlation.key(), correlation.value())));
            if (triggerMember || correlated) {
                affected.putIfAbsent(document.id(), resolved);
            }
        }
        return List.copyOf(affected.values());
    }

    private OperationDocument merge(
            BusinessOperation operation,
            List<Snapshot> affected,
            UUID winnerId,
            Map<TraceId, TraceSummary> current,
            Map<TraceId, ImportantTraceMetadata> important,
            long generation,
            Instant now,
            Lease lease) {
        Map<TraceId, Member> members = new LinkedHashMap<>();
        Map<CorrelationIdentity, StoredCorrelation> correlations = new LinkedHashMap<>();
        Instant candidateEnded = current.values().stream()
                .map(TraceSummary::end)
                .max(Comparator.naturalOrder())
                .orElseThrow();
        Instant endedAt = candidateEnded;
        boolean hasErrors = current.values().stream().anyMatch(summary -> summary.errorCount() > 0);
        boolean truncated = operation.truncated();
        boolean partial = false;
        Instant importantExpiry = null;
        for (Snapshot snapshot : affected) {
            OperationDocument document = snapshot.document();
            document.members().forEach(member -> members.put(member.traceId(), member));
            document.correlations()
                    .forEach(correlation -> correlations.put(CorrelationIdentity.of(correlation), correlation));
            endedAt = document.endedAt().isAfter(endedAt) ? document.endedAt() : endedAt;
            hasErrors |= document.hasErrors();
            truncated |= document.truncated();
            partial |= document.partial();
            importantExpiry = latest(importantExpiry, document.importantExpiresAt());
        }
        for (TraceSummary summary : current.values()) {
            Member previous = members.get(summary.traceId());
            members.put(
                    summary.traceId(),
                    new Member(
                            summary.traceId(),
                            summary.start(),
                            (previous != null && previous.hasErrors()) || summary.errorCount() > 0,
                            important.containsKey(summary.traceId())));
            importantExpiry = latest(
                    importantExpiry,
                    important.get(summary.traceId()) == null
                            ? null
                            : important.get(summary.traceId()).expiresAt());
        }
        operation.correlations().forEach(correlation -> {
            StoredCorrelation stored = new StoredCorrelation(
                    correlation.traceId(),
                    correlation.spanId().toHex(),
                    correlation.spanStart(),
                    operation.definition().name(),
                    correlation.key(),
                    correlation.value());
            correlations.putIfAbsent(CorrelationIdentity.of(stored), stored);
        });
        if (operation.truncated()) {
            members.values().removeIf(member -> !member.isImportant() && !current.containsKey(member.traceId()));
        }
        List<String> primaryValues = correlations.values().stream()
                .filter(correlation ->
                        correlation.key().equals(operation.definition().primaryKey()))
                .map(StoredCorrelation::value)
                .distinct()
                .sorted()
                .toList();
        Instant startedAt = members.values().stream()
                .map(Member::traceStartedAt)
                .min(Comparator.naturalOrder())
                .orElseGet(() -> current.values().stream()
                        .map(TraceSummary::start)
                        .min(Comparator.naturalOrder())
                        .orElseThrow());
        return new OperationDocument(
                winnerId,
                operation.definition().name(),
                DefinitionFingerprint.of(operation.definition()),
                generation,
                primaryValues,
                startedAt,
                endedAt,
                hasErrors,
                truncated,
                partial,
                now,
                importantExpiry,
                null,
                lease.fencingToken(),
                List.copyOf(members.values()),
                List.copyOf(correlations.values()));
    }

    private void writeCheckpoint(ProjectionCheckpoint checkpoint, long generation, Lease lease) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            leases.validate(lease, clock.instant());
            CheckpointData current = checkpointData(checkpoint.definitionName()).orElse(null);
            if (current != null && current.fencingToken > lease.fencingToken()) {
                throw new IllegalStateException("OpenSearch lease lost: newer checkpoint fencing token");
            }
            ObjectNode source = JSON.createObjectNode();
            source.put("schema_version", 1);
            source.put("definition_name", checkpoint.definitionName());
            source.put("definition_fingerprint", checkpoint.fingerprint());
            source.put("generation", generation);
            nullable(source, "last_received_at", checkpoint.lastReceivedAt());
            if (checkpoint.lastTraceId() == null) {
                source.putNull("last_trace_id");
            } else {
                source.put("last_trace_id", checkpoint.lastTraceId().toHex());
            }
            source.put("projected_at", checkpoint.projectedAt().toString());
            source.put("fencing_token", lease.fencingToken());
            Map<String, String> query = new HashMap<>();
            query.put("refresh", "wait_for");
            query.put("wait_for_active_shards", "1");
            if (current == null) {
                query.put("op_type", "create");
            } else {
                query.put("if_seq_no", Long.toString(current.seqNo));
                query.put("if_primary_term", Long.toString(current.primaryTerm));
            }
            HttpResult response = http.request(
                    "PUT", "/" + checkpointIndex + "/_doc/" + checkpoint.definitionName(), query, source.toString());
            if (response.status() == 409) {
                continue;
            }
            OperationHttpClient.require(response, "write operation checkpoint", current == null ? 201 : 200);
            return;
        }
        throw new IllegalStateException("Cannot write checkpoint after repeated CAS conflicts");
    }

    private Optional<CheckpointData> checkpointData(String definitionName) {
        HttpResult response = http.request(
                "GET", "/" + checkpointIndex + "/_doc/" + definitionName, Map.of("realtime", "true"), null);
        if (response.status() == 404) {
            return Optional.empty();
        }
        OperationHttpClient.require(response, "read operation checkpoint", 200);
        JsonNode source = response.body().get("_source");
        JsonNode received = source.get("last_received_at");
        JsonNode trace = source.get("last_trace_id");
        ProjectionCheckpoint checkpoint = new ProjectionCheckpoint(
                definitionName,
                source.get("definition_fingerprint").stringValue(),
                received == null || received.isNull() ? null : Instant.parse(received.stringValue()),
                trace == null || trace.isNull() ? null : TraceId.parse(trace.stringValue()),
                Instant.parse(source.get("projected_at").stringValue()));
        return Optional.of(new CheckpointData(
                checkpoint,
                source.get("generation").longValue(),
                source.get("fencing_token").longValue(),
                response.body().get("_seq_no").longValue(),
                response.body().get("_primary_term").longValue()));
    }

    /** Перезахватывает lease после expiry или test cleanup, не скрывая transport failures. */
    private void ensureLease(String definitionName) {
        if (currentLease == null) {
            if (!tryLock(definitionName)) {
                throw new IllegalStateException("OpenSearch lease lost: another owner is active");
            }
            return;
        }
        try {
            requireLease();
        } catch (IllegalStateException lost) {
            String leaseName = currentLease.name();
            if (!tryLock(
                    leaseName.equals(OpenSearchOperationWorkRequestRepository.PROJECTION_LEASE_NAME)
                            ? "all-definitions"
                            : definitionName)) {
                throw new IllegalStateException("OpenSearch lease lost: another owner is active");
            }
        }
    }

    private Lease requireLease() {
        Lease lease = currentLease;
        if (lease == null) {
            throw new IllegalStateException("Projection lease is not acquired");
        }
        leases.validate(lease, clock.instant());
        return lease;
    }

    private static void requireWritableToken(OperationDocument document, Lease lease) {
        if (document.fencingToken() > lease.fencingToken()) {
            throw new IllegalStateException("OpenSearch lease lost: newer operation fencing token");
        }
    }

    private static UUID operationId(BusinessOperation operation, TraceId trigger) {
        return UUID.nameUUIDFromBytes(
                (operation.definition().name() + ":" + trigger.toHex()).getBytes(StandardCharsets.UTF_8));
    }

    private static @Nullable Instant latest(@Nullable Instant left, @Nullable Instant right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return left.isAfter(right) ? left : right;
    }

    private static void nullable(ObjectNode source, String field, @Nullable Instant value) {
        if (value == null) {
            source.putNull(field);
        } else {
            source.put(field, value.toString());
        }
    }

    /** Checkpoint и скрытые generation/fencing/CAS поля, отсутствующие в публичном DTO. */
    private record CheckpointData(
            ProjectionCheckpoint checkpoint, long generation, long fencingToken, long seqNo, long primaryTerm) {}

    /** Естественный ключ correlation, сохраняющий trace/span происхождение при дедупликации. */
    private record CorrelationIdentity(
            TraceId traceId, String spanId, Instant spanStart, String definitionName, String key, String value) {
        private static CorrelationIdentity of(StoredCorrelation correlation) {
            return new CorrelationIdentity(
                    correlation.traceId(),
                    correlation.spanId(),
                    correlation.spanStart(),
                    correlation.definitionName(),
                    correlation.key(),
                    correlation.value());
        }
    }
}
