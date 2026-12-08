package ru.aasmc.tracing.collector.ingest.partition;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import ru.aasmc.tracing.collector.domain.retention.RetentionWindow;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository.Lease;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames.Bucket;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchIndexRepository;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;

/**
 * Ordinary retention поверх десятиминутных OpenSearch buckets. Инициализация схемы выполняется один раз, затем каждый
 * цикл обеспечивает {@code expiryBoundary..coverUntil} и reconciles read aliases. Expired indices сначала удаляются
 * из всех aliases, после чего каждый concrete delete получает отдельную realtime fencing-проверку. Потерянный lease
 * останавливает destructive шаг; повтор продолжает с оставшихся indices и не пересоздаёт удалённые старые buckets.
 *
 * <p>Metric names сохранены: {@code tcs.partitions.ahead} показывает минимальное общее покрытие families, а
 * {@code tcs.partitions.dropped} увеличивается только после фактического delete. Дополнительные tags
 * {@code backend=opensearch} и {@code family=span|attribute|resource} отличают ресурсные семейства без payload.
 */
public final class OpenSearchIndexMaintainer implements OrdinaryIndexMaintainer {

    private static final List<String> FAMILIES = List.of("span", "attribute", "resource");

    private final OpenSearchSchemaProvisioner schema;
    private final OpenSearchIndexRepository indices;
    private final OpenSearchLeaseRepository leases;
    private final RetentionWindow window;
    private final Clock clock;
    private final MeterRegistry registry;
    private final String owner;
    private final Duration leaseDuration;
    private final Map<String, Counter> droppedByFamily = new ConcurrentHashMap<>();
    private volatile boolean initialized;

    /**
     * Собирает maintenance с фиксированной десятиминутной сеткой Phase 1.
     *
     * @param schema provisioner templates/permanent resources; вызывается лениво один раз перед первым ensure
     * @param indices repository canonical buckets
     * @param leases общий acquire/validate lease repository с монотонным fencing token
     * @param window общий доменный retention contract
     * @param clock управляемые UTC-часы
     * @param registry registry существующих partition metrics
     * @param owner уникальный идентификатор ingester instance для lease
     * @param leaseDuration положительный срок lease; при истечении destructive операции останавливаются
     */
    public OpenSearchIndexMaintainer(
            OpenSearchSchemaProvisioner schema,
            OpenSearchIndexRepository indices,
            OpenSearchLeaseRepository leases,
            RetentionWindow window,
            Clock clock,
            MeterRegistry registry,
            String owner,
            Duration leaseDuration) {
        if (!window.partitionWidth().equals(IndexNames.BUCKET_DURATION)) {
            throw new IllegalArgumentException("OpenSearch ordinary retention requires a 10-minute partition width");
        }
        if (leaseDuration.isZero() || leaseDuration.isNegative()) {
            throw new IllegalArgumentException("OpenSearch retention lease duration must be positive");
        }
        if (owner == null || owner.isBlank()) {
            throw new IllegalArgumentException("OpenSearch retention lease owner must not be blank");
        }
        this.schema = schema;
        this.indices = indices;
        this.leases = leases;
        this.window = window;
        this.clock = clock;
        this.registry = registry;
        this.owner = owner;
        this.leaseDuration = leaseDuration;
        Gauge.builder("tcs.partitions.ahead", this, OpenSearchIndexMaintainer::coveredAheadSeconds)
                .tag("backend", "opensearch")
                .register(registry);
    }

    /**
     * Выполняет идемпотентный retention cycle. Alias diff применяется до первого delete и не возвращает expired
     * buckets в чтение при последующем частичном сбое: повторная инициализация схемы после первого успеха не
     * выполняется. Отсутствие активного lease у текущего экземпляра означает пропуск destructive шага, но ensure
     * current/future coverage уже выполнен и не откатывается.
     *
     * @return false только если другой owner удерживает неистёкший lease
     */
    @Override
    public boolean runOnce() {
        Instant now = clock.instant();
        ensure(now);
        Map<String, Set<String>> retained = new LinkedHashMap<>();
        Map<String, Set<Bucket>> expired = new LinkedHashMap<>();
        Instant dropBoundary = window.dropBoundary(now);
        for (String family : FAMILIES) {
            Set<Bucket> buckets = indices.ordinaryBuckets(family);
            Set<String> keep = new TreeSet<>();
            Set<Bucket> remove = new TreeSet<>((left, right) -> left.name().compareTo(right.name()));
            for (Bucket bucket : buckets) {
                if (bucket.upperBound().isAfter(dropBoundary)) {
                    keep.add(bucket.name());
                } else {
                    remove.add(bucket);
                }
            }
            retained.put(family, keep);
            expired.put(family, remove);
        }
        boolean hasExpired = expired.values().stream().anyMatch(buckets -> !buckets.isEmpty());
        if (!hasExpired) {
            retained.forEach(indices::reconcileReadAlias);
            return true;
        }
        Optional<Lease> acquired =
                leases.acquire(OpenSearchIndexRepository.ORDINARY_LEASE_NAME, owner, now, leaseDuration);
        if (acquired.isEmpty()) {
            return false;
        }
        Lease lease = acquired.orElseThrow();
        retained.forEach(indices::reconcileReadAlias);
        for (String family : FAMILIES) {
            for (Bucket bucket : expired.get(family)) {
                leases.validate(lease, clock.instant());
                if (indices.deleteBucket(bucket)) {
                    droppedCounter(family).increment();
                }
            }
        }
        return true;
    }

    /**
     * Немедленно обеспечивает buckets только от expiryBoundary до coverUntil и сразу reconciles read aliases, чтобы
     * retry увидел пересозданный bucket. Диапазон не зависит от receivedAt неудачной записи: late write в уже expired
     * bucket не воскрешает удалённый index или возвращает его в alias.
     *
     * @return всегда true после успешного ensure; provisioning не требует destructive lease
     */
    @Override
    public boolean ensureNow() {
        Instant now = clock.instant();
        ensure(now);
        Instant dropBoundary = window.dropBoundary(now);
        for (String family : FAMILIES) {
            Set<String> retained = indices.ordinaryBuckets(family).stream()
                    .filter(bucket -> bucket.upperBound().isAfter(dropBoundary))
                    .map(Bucket::name)
                    .collect(Collectors.toCollection(TreeSet::new));
            indices.reconcileReadAlias(family, retained);
        }
        return true;
    }

    private void ensure(Instant now) {
        initializeSchema();
        for (String family : FAMILIES) {
            indices.ensureBuckets(family, window.expiryBoundary(now), window.coverUntil(now));
        }
    }

    private void initializeSchema() {
        if (initialized) {
            return;
        }
        synchronized (this) {
            if (!initialized) {
                schema.provision();
                initialized = true;
            }
        }
    }

    private double coveredAheadSeconds() {
        try {
            return indices.coveredUntil(FAMILIES)
                    .map(covered -> (double) Math.max(
                            0L, Duration.between(clock.instant(), covered).toSeconds()))
                    .orElse(0.0);
        } catch (RuntimeException exception) {
            return 0.0;
        }
    }

    private Counter droppedCounter(String family) {
        return droppedByFamily.computeIfAbsent(
                family,
                name -> Counter.builder("tcs.partitions.dropped")
                        .tag("table", tableName(name))
                        .tag("family", name)
                        .tag("backend", "opensearch")
                        .register(registry));
    }

    private static String tableName(String family) {
        return family.equals("attribute") ? "trace_attribute" : family;
    }
}
