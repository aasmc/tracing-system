package ru.aasmc.tracing.collector.ingest;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.jspecify.annotations.Nullable;
import org.springframework.transaction.annotation.Transactional;
import ru.aasmc.tracing.collector.domain.attribute.SearchableKeys;
import ru.aasmc.tracing.collector.domain.retention.RetentionWindow;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.ingest.decode.DecodedRecord;
import ru.aasmc.tracing.collector.ingest.decode.DecodedResourceSpans;
import ru.aasmc.tracing.collector.ingest.decode.DecodedScopeSpans;
import ru.aasmc.tracing.collector.ingest.decode.OtlpRecordDecoder;
import ru.aasmc.tracing.collector.ingest.decode.RejectionReason;
import ru.aasmc.tracing.collector.ingest.important.ImportantTraceIngest;
import ru.aasmc.tracing.collector.ingest.kafka.DeadLetterPublisher;
import ru.aasmc.tracing.collector.ingest.write.IngestBatchBuilder;
import ru.aasmc.tracing.collector.ingest.write.ResourceWriteCache;
import ru.aasmc.tracing.collector.ingest.write.ResourceWriteCache.BucketResourceWrite;
import ru.aasmc.tracing.collector.persistence.ImportantCopyResult;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;

/**
 * Обрабатывает один пакет опроса Kafka; смещения консьюмер фиксирует только после полного успешного возврата.
 *
 * <p>Судьба каждой записи решается по её метке (времени приёма) до разбора: запись старше окна хранения
 * пропускается (её смещение всё равно фиксируется — догонять её некуда, партиции уже удалены); запись дальше
 * допуска в будущем уходит в мёртвую очередь с причиной {@code FUTURE_TIMESTAMP}. Остальные записи разбираются:
 * отклонённые — в мёртвую очередь с причиной, принятые — в пакет записи. Поисковые ключи каждой записи —
 * объединение заголовков {@code tcs-searchable-attribute} и настроенных дополнительных ключей.
 *
 * <p>Ordinary OpenSearch documents записываются первыми, затем writer публикует существующий JDBC work request,
 * и только после его возврата выполняется important processing. Эти шаги не образуют распределённую транзакцию:
 * сбой work/important не откатывает OpenSearch. Kafka повторяет пакет, deterministic create подтверждает уже
 * принятые documents по content hash, а JDBC work повторяется по прежним правилам. Ресурс исключается из ordinary
 * записи только если он свеж во всех buckets пакета; новая bucket/resource пара не подавляется другим bucket.
 * Хеши попадают в кеш только после commit оставшейся JDBC-транзакции, поэтому неуспешный пакет не скрывает их при повторе.
 *
 * <p>Метод не трогает метрики: итог возвращается {@link IngestResult}, и счётчики записывает слушатель только
 * после успешного возврата — иначе повтор пакета после сбоя задваивал бы их.
 */
public class IngestService {

    /** Проводной контракт стартера: повторяемый заголовок записи с поисковым ключом атрибута. */
    public static final String SEARCHABLE_ATTRIBUTE_HEADER = "tcs-searchable-attribute";

    private final OtlpRecordDecoder decoder;
    private final IngestBatchBuilder batchBuilder;
    private final SpanBatchWriter writer;
    private final ResourceWriteCache resourceCache;
    private final DeadLetterPublisher deadLetters;
    private final RetentionWindow retentionWindow;
    private final Collection<String> configuredSearchableKeys;
    private final Clock clock;
    private final ImportantTraceIngest importantIngest;

    public IngestService(
            OtlpRecordDecoder decoder,
            IngestBatchBuilder batchBuilder,
            SpanBatchWriter writer,
            ResourceWriteCache resourceCache,
            DeadLetterPublisher deadLetters,
            RetentionWindow retentionWindow,
            Collection<String> configuredSearchableKeys,
            Clock clock,
            ImportantTraceIngest importantIngest) {
        this.decoder = decoder;
        this.batchBuilder = batchBuilder;
        this.writer = writer;
        this.resourceCache = resourceCache;
        this.deadLetters = deadLetters;
        this.retentionWindow = retentionWindow;
        this.configuredSearchableKeys = List.copyOf(configuredSearchableKeys);
        this.clock = clock;
        this.importantIngest = importantIngest;
    }

    /**
     * Обрабатывает пакет опроса.
     *
     * @param records записи пакета в порядке опроса
     * @return итог обработки; вызывающий записывает по нему метрики только после полного успеха
     */
    @Transactional
    public IngestResult ingest(List<ConsumerRecord<String, byte[]>> records) {
        Instant now = clock.instant();
        int expired = 0;
        int deadLettered = 0;
        int keyMismatches = 0;
        List<IngestBatchBuilder.StampedRecord> accepted = new ArrayList<>(records.size());
        for (ConsumerRecord<String, byte[]> record : records) {
            if (record.timestamp() == ConsumerRecord.NO_TIMESTAMP) {
                // записи без метки времени: возраст не проверить, а хранить без времени приёма некуда
                expired++;
                continue;
            }
            Instant receivedAt = Instant.ofEpochMilli(record.timestamp());
            if (retentionWindow.isExpired(receivedAt, now)) {
                expired++;
                continue;
            }
            if (retentionWindow.isTooFarInFuture(receivedAt, now)) {
                deadLetters.publish(record, RejectionReason.FUTURE_TIMESTAMP, null);
                deadLettered++;
                continue;
            }
            switch (decoder.decode(record.value())) {
                case DecodedRecord.Accepted decoded -> {
                    if (keyMismatch(decoded, record.key())) {
                        keyMismatches++;
                    }
                    accepted.add(new IngestBatchBuilder.StampedRecord(decoded, receivedAt, searchableKeys(record)));
                }
                case DecodedRecord.Rejected rejected -> {
                    deadLetters.publish(record, rejected.reason(), rejected.detail());
                    deadLettered++;
                }
            }
        }
        IngestBatchBuilder.BuiltBatch built = batchBuilder.build(accepted);
        IngestBatch ordinaryBatch = withoutFreshResources(built.batch());
        writer.write(ordinaryBatch);
        // ordinary и work уже завершены; сбой important откатит только JDBC-часть, а Kafka replay
        // подтвердит ordinary documents повторным deterministic create. Important получает полный пакет:
        // свежесть ordinary resource не означает его видимость в search для нового трейса.
        ImportantCopyResult important = importantIngest.ingest(built.batch(), now);
        recordWrittenResources(ordinaryBatch);
        return IngestResult.of(
                records.size(),
                ordinaryBatch,
                expired,
                deadLettered,
                keyMismatches,
                built.tooLongValues(),
                important.traces(),
                important.spansCopied());
    }

    /**
     * Ключ записи продюсер ставит равным идентификатору трейса полезной нагрузки. Ключу не доверяют:
     * идентификаторы берутся из payload, а расхождение лишь считается. Запись без спанов расхождения не даёт.
     */
    private static boolean keyMismatch(DecodedRecord.Accepted record, @Nullable String key) {
        boolean hasSpans = false;
        for (DecodedResourceSpans resourceSpans : record.resourceSpans()) {
            for (DecodedScopeSpans scopeSpans : resourceSpans.scopes()) {
                for (Span span : scopeSpans.spans()) {
                    hasSpans = true;
                    if (key != null && span.traceId().toHex().equals(key)) {
                        return false;
                    }
                }
            }
        }
        return hasSpans;
    }

    private SearchableKeys searchableKeys(ConsumerRecord<String, byte[]> record) {
        List<String> declared = new ArrayList<>();
        for (Header header : record.headers().headers(SEARCHABLE_ATTRIBUTE_HEADER)) {
            byte[] value = header.value();
            if (value != null) {
                declared.add(new String(value, StandardCharsets.UTF_8));
            }
        }
        return SearchableKeys.of(declared, configuredSearchableKeys);
    }

    /**
     * Убирает ресурс только если он свеж во всех buckets спанов пакета. Даже одна новая bucket/resource пара
     * сохраняет ResourceRow, но writer создаёт fan-out только в stale buckets; fresh pairs не попадают в Bulk и
     * не обновляются в cache после записи.
     */
    private IngestBatch withoutFreshResources(IngestBatch batch) {
        List<BucketResourceWrite> writes = resourceWrites(batch);
        List<ResourceRow> stale = batch.resources().stream()
                .filter(row -> writes.stream()
                        .anyMatch(write -> write.resourceHash() == row.hash()
                                && resourceCache.isStale(write.resourceHash(), write.bucket())))
                .toList();
        return new IngestBatch(stale, batch.spans(), batch.attributes());
    }

    /** Запоминает только фактически записанные stale пары, не обновляя freshness неизменных fresh buckets. */
    private void recordWrittenResources(IngestBatch batch) {
        if (batch.resources().isEmpty()) {
            return;
        }
        List<BucketResourceWrite> actuallyWritten = resourceWrites(batch).stream()
                .filter(write -> resourceCache.isStale(write.resourceHash(), write.bucket()))
                .toList();
        resourceCache.recordOnCommit(actuallyWritten);
    }

    /** Вычисляет различные bucket/resource пары и наибольшее receivedAt ресурса внутри каждого bucket. */
    private List<BucketResourceWrite> resourceWrites(IngestBatch batch) {
        Map<BucketResourceWrite, Instant> latestByBucket = new LinkedHashMap<>();
        batch.spans().forEach(span -> {
            BucketResourceWrite candidate = resourceCache.at(span.resourceHash(), span.receivedAt());
            latestByBucket.merge(
                    candidate,
                    candidate.seenAt(),
                    (existing, incoming) -> incoming.isAfter(existing) ? incoming : existing);
        });
        return latestByBucket.entrySet().stream()
                .map(entry -> new BucketResourceWrite(
                        entry.getKey().resourceHash(), entry.getKey().bucket(), entry.getValue()))
                .toList();
    }
}
