package ru.aasmc.tracing.collector.opensearch.important;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.codec.DocumentIds;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceIdStreams;
import ru.aasmc.tracing.collector.opensearch.write.OpenSearchBulkExecutor;
import ru.aasmc.tracing.collector.opensearch.write.OpenSearchBulkExecutor.CreateOperation;
import ru.aasmc.tracing.collector.persistence.ImportantCopyResult;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanRow;
import tools.jackson.databind.node.ObjectNode;

/**
 * Идемпотентно копирует important children и обновляет per-trace registry без иллюзии распределённой транзакции.
 * Текущий batch объединяется с прежними ordinary документами, поэтому незавершённый refresh не теряет spans.
 * Registry создаётся после children; существующий LIVE обновляется CAS. DELETING отклоняет запись и заставляет
 * вызывающий Kafka/backfill повторить пакет и перечитать состояние.
 */
public final class OpenSearchImportantTraceWriter implements ImportantTraceWriter {

    private static final IngestBatch EMPTY_BATCH = new IngestBatch(List.of(), List.of(), List.of());
    private static final int REGISTRY_ATTEMPTS = 5;
    private static final int RESOURCE_ATTEMPTS = 3;

    private final ImportantOpenSearchStore store;
    private final OpenSearchQueryExecutor executor;
    private final OrdinaryImportantBatchLoader loader;
    private final OpenSearchBulkExecutor bulk;
    private final OperationWorkRequestRepository workRequests;
    private final OpenSearchImportantTraceMaintenanceRepository maintenance;
    private final ImportantDocuments documents = new ImportantDocuments();
    private final String prefix;

    /** Создаёт production writer с bounded Bulk и существующим project work-request портом. */
    public OpenSearchImportantTraceWriter(
            OpenSearchClient client,
            OpenSearchQueryExecutor executor,
            OperationWorkRequestRepository workRequests,
            MeterRegistry registry,
            String prefix) {
        this.store = new ImportantOpenSearchStore(client, prefix);
        this.executor = executor;
        this.loader = new OrdinaryImportantBatchLoader(executor, prefix);
        this.bulk = new OpenSearchBulkExecutor(
                client, registry, 5_000, 15L * 1024 * 1024, 6, Duration.ofMillis(50), Duration.ofSeconds(2));
        this.workRequests = workRequests;
        this.maintenance = new OpenSearchImportantTraceMaintenanceRepository(client, prefix);
        this.prefix = prefix;
    }

    /** Возвращает первое время только живых LIVE registry, читая каждый документ realtime. */
    @Override
    public Map<UUID, Instant> findUnexpiredTraceFirstReceived(Collection<UUID> traceIds, Instant now) {
        Map<UUID, Instant> result = new LinkedHashMap<>();
        traceIds.stream()
                .distinct()
                .sorted()
                .forEach(traceId -> store.registry(TraceId.fromUuid(traceId))
                        .filter(snapshot -> snapshot.document().liveAt(now))
                        .ifPresent(snapshot ->
                                result.put(traceId, snapshot.document().firstReceivedAt())));
        return result;
    }

    /** Вычисляет статистику backfill только по живым ordinary spans. */
    @Override
    public Map<UUID, TraceStats> findTraceStats(Collection<UUID> traceIds) {
        return stats(loader.load(traceIds, EMPTY_BATCH));
    }

    /** Объединяет прежние ordinary spans с текущим batch, который ещё может быть невидим search. */
    @Override
    public Map<UUID, TraceStats> findTraceStats(IngestBatch batch, Collection<UUID> traceIds) {
        return stats(loader.load(traceIds, batch));
    }

    /** Копирует backfill-страницу из ordinary OpenSearch, не обращаясь к PostgreSQL ordinary tables. */
    @Override
    public ImportantCopyResult copyImportant(List<ImportantTraceCopy> traces, Instant now) {
        if (traces.isEmpty()) {
            return ImportantCopyResult.EMPTY;
        }
        List<UUID> ids = traces.stream().map(ImportantTraceCopy::traceId).toList();
        return copy(loader.load(ids, EMPTY_BATCH), traces, now);
    }

    /** Копирует production batch и прежние ordinary spans, сохраняя полный трейс при позднем совпадении. */
    @Override
    public ImportantCopyResult copyImportant(IngestBatch batch, List<ImportantTraceCopy> traces, Instant now) {
        if (traces.isEmpty()) {
            return ImportantCopyResult.EMPTY;
        }
        List<UUID> ids = traces.stream().map(ImportantTraceCopy::traceId).toList();
        return copy(loader.load(ids, batch), traces, now);
    }

    /** Находит AND-кандидатов bounded ASC intersection с возобновляемым trace ID cursor. */
    @Override
    public List<UUID> findMatchingTraceIds(List<KeyValue> criteria, UUID afterTraceId, int limit) {
        List<KeyValue> distinct = criteria.stream().distinct().toList();
        if (distinct.isEmpty()) {
            throw new IllegalArgumentException("Important backfill requires at least one criterion");
        }
        if (limit < 1) {
            throw new IllegalArgumentException("Important backfill page size must be positive");
        }
        try (OpenSearchReadSession session = executor.open(prefix + "-attribute-read-v1")) {
            List<Query> filters = distinct.stream()
                    .map(criterion -> Query.of(query -> query.bool(bool -> bool.filter(List.of(
                            Query.of(q -> q.term(term -> term.field("key").value(FieldValue.of(criterion.key())))),
                            Query.of(q ->
                                    q.term(term -> term.field("value").value(FieldValue.of(criterion.value())))))))))
                    .toList();
            TraceId cursor = afterTraceId.equals(new UUID(0, 0)) ? null : TraceId.fromUuid(afterTraceId);
            return OpenSearchTraceIdStreams.intersect(
                            session, filters, cursor, Math.min(limit, 1_000), limit, SortOrder.Asc)
                    .stream()
                    .map(TraceId::toUuid)
                    .toList();
        }
    }

    /** Делегирует безопасную очистку CAS/fencing repository; maintenance использует прежний доменный порт. */
    @Override
    public int deleteExpired(Instant now, int limit) {
        return maintenance.deleteExpired(now, limit);
    }

    /** Удаляет только resources без ссылающихся important spans ограниченной страницей. */
    @Override
    public int deleteOrphanedResources(int limit) {
        return maintenance.deleteOrphanedResources(limit);
    }

    private ImportantCopyResult copy(IngestBatch source, List<ImportantTraceCopy> traces, Instant now) {
        int copiedSpans = 0;
        for (ImportantTraceCopy trace : traces) {
            IngestBatch traceBatch = only(source, trace.traceId());
            copiedSpans += copyChildren(traceBatch, trace);
            updateRegistry(trace, now);
        }
        workRequests.request(
                traces.stream().map(ImportantTraceCopy::traceId).distinct().toList(), now);
        return new ImportantCopyResult(traces.size(), copiedSpans);
    }

    /** Записывает spans/attributes/resources в указанном порядке и перечитывает DELETING перед каждым family. */
    private int copyChildren(IngestBatch batch, ImportantTraceCopy trace) {
        TraceId traceId = TraceId.fromUuid(trace.traceId());
        ensureWritable(traceId);
        List<SpanRow> spans = batch.spans();
        List<String> spanIds = spans.stream().map(DocumentIds::importantSpan).toList();
        Set<String> existingSpans = store.existingDocuments("important-span", spanIds, traceId.toHex());
        bulk.execute(spans.stream()
                .map(span -> new CreateOperation(
                        store.index("important-span"),
                        DocumentIds.importantSpan(span),
                        traceId.toHex(),
                        documents.span(span)))
                .toList());

        ensureWritable(traceId);
        Map<String, Long> resourceBySpan = new HashMap<>();
        spans.forEach(span -> resourceBySpan.put(
                DocumentIds.traceId(span.traceId()) + ':' + DocumentIds.spanId(span.spanId()), span.resourceHash()));
        bulk.execute(batch.attributes().stream()
                .map(attribute -> new CreateOperation(
                        store.index("important-attribute"),
                        DocumentIds.importantAttribute(attribute),
                        traceId.toHex(),
                        documents.attribute(
                                attribute,
                                resourceBySpan.get(DocumentIds.traceId(attribute.traceId())
                                        + ':'
                                        + DocumentIds.spanId(attribute.spanId())))))
                .toList());

        ensureWritable(traceId);
        copyResources(batch, traceId);
        ensureWritable(traceId);
        return (int) spanIds.stream().filter(id -> !existingSpans.contains(id)).count();
    }

    /** Сливает resource last_seen_at realtime+CAS, а отсутствующие resources добавляет deterministic create. */
    private void copyResources(IngestBatch batch, TraceId traceId) {
        Map<Long, ResourceRow> resources = new LinkedHashMap<>();
        batch.resources().forEach(resource -> resources.put(resource.hash(), resource));
        List<SpanRow> distinct = batch.spans().stream()
                .collect(Collectors.toMap(
                        SpanRow::resourceHash,
                        span -> span,
                        (left, right) -> left.receivedAt().isAfter(right.receivedAt()) ? left : right,
                        LinkedHashMap::new))
                .values()
                .stream()
                .toList();
        List<CreateOperation> creates = new ArrayList<>();
        for (SpanRow span : distinct) {
            ResourceRow resource = resources.get(span.resourceHash());
            if (resource == null) {
                continue;
            }
            String id = DocumentIds.importantResource(span.traceId(), span.resourceHash());
            ObjectNode source = documents.resource(span, resource);
            var existing = store.document("important-resource", id, traceId.toHex());
            if (existing.isEmpty()) {
                creates.add(new CreateOperation(store.index("important-resource"), id, traceId.toHex(), source));
                continue;
            }
            mergeResource(traceId, id, existing.orElseThrow(), source);
        }
        bulk.execute(creates);
    }

    /** Повторяет CAS resource при concurrent late span и сохраняет максимальный last_seen_at. */
    private void mergeResource(
            TraceId traceId, String id, ImportantOpenSearchStore.DocumentSnapshot initial, ObjectNode incoming) {
        ImportantOpenSearchStore.DocumentSnapshot current = initial;
        for (int attempt = 0; attempt < RESOURCE_ATTEMPTS; attempt++) {
            ObjectNode merged = incoming.deepCopy();
            Instant oldSeen = Instant.parse(current.source().get("last_seen_at").stringValue());
            Instant newSeen = Instant.parse(incoming.get("last_seen_at").stringValue());
            if (oldSeen.isAfter(newSeen)) {
                merged.put("last_seen_at", oldSeen.toString());
                merged.put("content_hash", ImportantDocuments.hash(merged));
            }
            if (merged.equals(current.source())) {
                return;
            }
            if (store.putDocument("important-resource", id, traceId.toHex(), current, merged)) {
                return;
            }
            current = store.document("important-resource", id, traceId.toHex()).orElseThrow();
        }
        throw new IllegalStateException("Important resource update keeps conflicting; retry the batch");
    }

    /** Создаёт/обновляет registry с ограниченным CAS retry; повтор правила не меняет expiry или snapshot. */
    private void updateRegistry(ImportantTraceCopy trace, Instant now) {
        TraceId traceId = TraceId.fromUuid(trace.traceId());
        for (int attempt = 0; attempt < REGISTRY_ATTEMPTS; attempt++) {
            var current = store.registry(traceId);
            if (current.isPresent()
                    && ImportantRegistryDocument.DELETING.equals(
                            current.orElseThrow().document().state())) {
                throw deleting(traceId);
            }
            if (current.isEmpty() && trace.matches().isEmpty()) {
                throw new IllegalStateException("Important registry disappeared while copying an existing trace");
            }
            ImportantRegistryDocument merged = current.isEmpty()
                    ? ImportantRegistryDocument.create(trace, now)
                    : current.orElseThrow().document().merge(trace, now);
            ImportantOpenSearchStore.RegistrySnapshot expected = current.orElse(null);
            if (store.putRegistry(expected, merged, current.isEmpty())) {
                return;
            }
        }
        throw new IllegalStateException("Important registry update keeps conflicting; retry the batch");
    }

    /** Запрещает children для DELETING до Bulk; CAS registry остаётся финальной fencing-проверкой. */
    private void ensureWritable(TraceId traceId) {
        store.registry(traceId)
                .filter(snapshot -> ImportantRegistryDocument.DELETING.equals(
                        snapshot.document().state()))
                .ifPresent(snapshot -> {
                    throw deleting(traceId);
                });
    }

    private static IllegalStateException deleting(TraceId traceId) {
        return new IllegalStateException("Important trace is DELETING; retry after cleanup: " + traceId.toHex());
    }

    private static IngestBatch only(IngestBatch source, UUID traceId) {
        List<SpanRow> spans = source.spans().stream()
                .filter(span -> span.traceId().equals(traceId))
                .toList();
        Set<Long> hashes = spans.stream().map(SpanRow::resourceHash).collect(Collectors.toSet());
        return new IngestBatch(
                source.resources().stream()
                        .filter(resource -> hashes.contains(resource.hash()))
                        .toList(),
                spans,
                source.attributes().stream()
                        .filter(attribute -> attribute.traceId().equals(traceId))
                        .toList());
    }

    private static Map<UUID, TraceStats> stats(IngestBatch batch) {
        Map<UUID, TraceStatsAccumulator> result = new LinkedHashMap<>();
        batch.spans()
                .forEach(span -> result.computeIfAbsent(span.traceId(), ignored -> new TraceStatsAccumulator())
                        .add(span));
        Map<UUID, TraceStats> converted = new LinkedHashMap<>();
        result.forEach((traceId, stats) -> converted.put(traceId, stats.build()));
        return converted;
    }

    /** Минимальный accumulator batch stats; registry отдельно сохраняет первый приём после ordinary expiry. */
    private static final class TraceStatsAccumulator {
        private Instant first;
        private Instant last;
        private boolean errors;

        private void add(SpanRow span) {
            if (first == null || span.receivedAt().isBefore(first)) {
                first = span.receivedAt();
            }
            if (last == null || span.receivedAt().isAfter(last)) {
                last = span.receivedAt();
            }
            errors |= span.statusCode() == 2;
        }

        private TraceStats build() {
            return new TraceStats(first, last, errors);
        }
    }
}
