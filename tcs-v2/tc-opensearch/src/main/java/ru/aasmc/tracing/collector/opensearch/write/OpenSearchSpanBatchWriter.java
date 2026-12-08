package ru.aasmc.tracing.collector.opensearch.write;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiPredicate;
import org.opensearch.client.opensearch.OpenSearchClient;
import ru.aasmc.tracing.collector.opensearch.codec.AttributeDocument;
import ru.aasmc.tracing.collector.opensearch.codec.DocumentIds;
import ru.aasmc.tracing.collector.opensearch.codec.OpenSearchDocumentMapper;
import ru.aasmc.tracing.collector.opensearch.codec.ResourceDocument;
import ru.aasmc.tracing.collector.opensearch.codec.SpanDocument;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.collector.opensearch.write.OpenSearchBulkExecutor.CreateOperation;
import ru.aasmc.tracing.collector.persistence.AttributeRow;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.SpanRow;

/**
 * OpenSearch-адаптер ordinary {@link SpanBatchWriter}. Каждый receivedAt направляется только в свой concrete bucket;
 * внутри bucket выполняются resources, затем spans, затем attributes. ResourceRow разворачивается только в те
 * buckets со спанами того же resourceHash, для которых resourceWriteFilter возвращает true, с дедупликацией по
 * bucket/hash и bucket-local seen_at. Fresh bucket/resource пары не меняют seen_at/content_hash, поэтому mixed
 * fresh/stale replay не приводит к 409. Trace reader находит ресурс каждого спана даже при split trace. Executor
 * ограничивает sub-bulk по bytes/actions,
 * использует routing и deterministic create IDs, поэтому повтор пакета не создаёт дублей.
 *
 * <p>Сначала полностью завершается ordinary Bulk-запись, затем OpenSearch work request фиксирует trace IDs. Только
 * после этого управление возвращается в ingest, где выполняется important processing. Если important/work шаг упал,
 * Kafka повторяет весь пакет: ordinary документы подтверждаются по content hash, а versioned work сохраняет
 * идемпотентность. OpenSearch не откатывает уже принятые documents при ошибке последующего шага.
 */
public final class OpenSearchSpanBatchWriter implements SpanBatchWriter {

    private static final int MAX_ACTIONS = 5_000;
    private static final long MAX_BYTES = 15L * 1024 * 1024;
    private static final int MAX_ATTEMPTS = 6;
    private static final Duration INITIAL_BACKOFF = Duration.ofMillis(50);
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(2);
    private static final BiPredicate<Long, Instant> WRITE_ALL = (resourceHash, bucket) -> true;

    private final OpenSearchBulkExecutor executor;
    private final OperationWorkRequestRepository workRequests;
    private final String prefix;
    private final Duration bucketDuration;
    private final BiPredicate<Long, Instant> resourceWriteFilter;
    private final OpenSearchDocumentMapper mapper = new OpenSearchDocumentMapper();

    /**
     * Создаёт production writer с консервативными стартовыми пределами Bulk и bounded retry.
     *
     * @param client client текущего приложения
     * @param workRequests versioned OpenSearch operation work repository
     * @param prefix безопасный префикс versioned ordinary indices, например {@code tc}
     * @param registry registry для Bulk-метрик без payload
     */
    public OpenSearchSpanBatchWriter(
            OpenSearchClient client,
            OperationWorkRequestRepository workRequests,
            String prefix,
            MeterRegistry registry) {
        this(client, workRequests, prefix, registry, WRITE_ALL);
    }

    /**
     * Создаёт writer с фильтром freshness по bucket/resourceHash. Предикат вызывается до создания ResourceRow и
     * content hash: fresh pair не попадает в Bulk, тогда как stale pair записывается ровно один раз.
     *
     * @param client client текущего приложения
     * @param workRequests OpenSearch work request port
     * @param prefix префикс ordinary indices
     * @param registry registry для Bulk-метрик без payload
     * @param resourceWriteFilter {@code true} только для bucket/resource пары, которую требуется записать
     */
    public OpenSearchSpanBatchWriter(
            OpenSearchClient client,
            OperationWorkRequestRepository workRequests,
            String prefix,
            MeterRegistry registry,
            BiPredicate<Long, Instant> resourceWriteFilter) {
        this(client, workRequests, prefix, registry, resourceWriteFilter, IndexNames.BUCKET_DURATION);
    }

    /** Создаёт writer с той же bucket-сеткой, которую обслуживают migrator и retention. */
    public OpenSearchSpanBatchWriter(
            OpenSearchClient client,
            OperationWorkRequestRepository workRequests,
            String prefix,
            MeterRegistry registry,
            BiPredicate<Long, Instant> resourceWriteFilter,
            Duration bucketDuration) {
        this(
                new OpenSearchBulkExecutor(
                        client, registry, MAX_ACTIONS, MAX_BYTES, MAX_ATTEMPTS, INITIAL_BACKOFF, MAX_BACKOFF),
                workRequests,
                prefix,
                resourceWriteFilter,
                bucketDuration);
    }

    /**
     * Собирает writer с отдельно настроенным executor для небольших integration fixtures и fault injection.
     * Production configuration использует главный конструктор, поэтому тестовые пределы не становятся настройками
     * приложения.
     *
     * @param executor executor с выбранными пределами split/retry
     * @param workRequests OpenSearch work request port
     * @param prefix префикс ordinary indices
     */
    OpenSearchSpanBatchWriter(
            OpenSearchBulkExecutor executor, OperationWorkRequestRepository workRequests, String prefix) {
        this(executor, workRequests, prefix, WRITE_ALL);
    }

    /**
     * Собирает writer с фильтром и отдельным executor.
     *
     * @param executor executor с выбранными пределами split/retry
     * @param workRequests OpenSearch work request port
     * @param prefix префикс ordinary indices
     * @param resourceWriteFilter фильтр записываемых bucket/resource пар
     */
    OpenSearchSpanBatchWriter(
            OpenSearchBulkExecutor executor,
            OperationWorkRequestRepository workRequests,
            String prefix,
            BiPredicate<Long, Instant> resourceWriteFilter) {
        this(executor, workRequests, prefix, resourceWriteFilter, IndexNames.BUCKET_DURATION);
    }

    OpenSearchSpanBatchWriter(
            OpenSearchBulkExecutor executor,
            OperationWorkRequestRepository workRequests,
            String prefix,
            BiPredicate<Long, Instant> resourceWriteFilter,
            Duration bucketDuration) {
        this.executor = executor;
        this.workRequests = workRequests;
        this.prefix = prefix;
        this.bucketDuration = bucketDuration;
        this.resourceWriteFilter = resourceWriteFilter;
        IndexNames.bucket(prefix + "-span-v1-", Instant.EPOCH, bucketDuration);
    }

    /**
     * Полностью записывает ordinary пакет и лишь затем публикует operation work request. Пустой пакет не вызывает
     * OpenSearch. Missing bucket пробрасывается как {@link BulkFailure.Category#EXPIRED_BUCKET}; writer
     * никогда не создаёт его сам и потому не может воскресить expired retention bucket.
     *
     * @param batch неизменяемый persistence batch, возможно пустой
     * @throws BulkFailure при любом недоказанном ordinary результате или конфликте natural ID
     */
    @Override
    public void write(IngestBatch batch) {
        Map<Instant, BucketOperations> buckets = prepare(batch);
        buckets.forEach((receivedAt, operations) -> {
            executor.execute(operations.resources);
            executor.execute(operations.spans);
            executor.execute(operations.attributes);
        });
        if (!batch.spans().isEmpty()) {
            workRequests.request(
                    batch.spans().stream().map(SpanRow::traceId).distinct().toList(),
                    batch.spans().getFirst().receivedAt());
        }
    }

    private Map<Instant, BucketOperations> prepare(IngestBatch batch) {
        Map<SpanKey, Long> resourceHashes = new HashMap<>();
        for (SpanRow row : batch.spans()) {
            resourceHashes.put(new SpanKey(row.receivedAt(), row.traceId(), row.spanId()), row.resourceHash());
        }
        Map<Long, ResourceRow> resourcesByHash = new HashMap<>();
        batch.resources().forEach(row -> resourcesByHash.put(row.hash(), row));
        Map<ResourceBucket, Instant> resourceBuckets = new TreeMap<>(
                Comparator.comparing(ResourceBucket::bucket).thenComparingLong(ResourceBucket::resourceHash));
        for (SpanRow span : batch.spans()) {
            ResourceBucket key = new ResourceBucket(span.resourceHash(), bucketStart(span.receivedAt()));
            resourceBuckets.merge(
                    key, span.receivedAt(), (existing, incoming) -> incoming.isAfter(existing) ? incoming : existing);
        }
        Map<Instant, BucketOperations> buckets = new TreeMap<>();
        resourceBuckets.forEach((key, seenAt) -> {
            if (!resourceWriteFilter.test(key.resourceHash(), key.bucket())) {
                return;
            }
            ResourceRow source = resourcesByHash.get(key.resourceHash());
            if (source == null) {
                return;
            }
            ResourceRow bucketRow = new ResourceRow(source.hash(), source.attributesJson(), source.schemaUrl(), seenAt);
            ResourceDocument document = mapper.resource(bucketRow);
            buckets.computeIfAbsent(key.bucket(), ignored -> new BucketOperations())
                    .resources
                    .add(new CreateOperation(
                            index("resource", key.bucket()),
                            DocumentIds.resource(bucketRow),
                            document.resourceHash(),
                            document.toJson(),
                            true));
        });
        for (SpanRow row : batch.spans()) {
            SpanDocument document = mapper.span(row);
            buckets.computeIfAbsent(row.receivedAt(), ignored -> new BucketOperations())
                    .spans
                    .add(new CreateOperation(
                            index("span", row.receivedAt()),
                            DocumentIds.span(row),
                            document.traceId(),
                            document.toJson()));
        }
        for (AttributeRow row : batch.attributes()) {
            Long resourceHash = resourceHashes.get(new SpanKey(row.receivedAt(), row.traceId(), row.spanId()));
            if (resourceHash == null) {
                throw new IllegalArgumentException("Attribute row has no matching span resource in the ingest batch");
            }
            AttributeDocument document = mapper.attribute(row, resourceHash);
            buckets.computeIfAbsent(row.receivedAt(), ignored -> new BucketOperations())
                    .attributes
                    .add(new CreateOperation(
                            index("attribute", row.receivedAt()),
                            DocumentIds.attribute(row),
                            document.traceId(),
                            document.toJson()));
        }
        return buckets;
    }

    private String index(String family, Instant receivedAt) {
        return IndexNames.bucket(prefix + "-" + family + "-v1-", receivedAt, bucketDuration)
                .name();
    }

    /** Возвращает нижнюю границу concrete bucket для дедупликации resource fan-out. */
    private Instant bucketStart(Instant receivedAt) {
        return IndexNames.bucket(prefix + "-resource-v1-", receivedAt, bucketDuration)
                .lowerBound();
    }

    /** Изменяемый accumulator только на этапе prepare; executor получает неизменяемые split-списки. */
    private static final class BucketOperations {
        private final List<CreateOperation> resources = new ArrayList<>();
        private final List<CreateOperation> spans = new ArrayList<>();
        private final List<CreateOperation> attributes = new ArrayList<>();
    }

    /** Пара, определяющая один resource document; seenAt вычисляется отдельно и не входит в ключ. */
    private record ResourceBucket(long resourceHash, Instant bucket) {}

    /** Полный natural key спана внутри пакета; receivedAt отличает одинаковые trace/span IDs в разных buckets. */
    private record SpanKey(Instant receivedAt, UUID traceId, long spanId) {}
}
