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
import ru.aasmc.tracing.collector.persistence.ImportantCopyResult;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;

/**
 * Обрабатывает один пакет опроса Kafka в одной транзакции базы; смещения консьюмер фиксирует после её коммита.
 *
 * <p>Судьба каждой записи решается по её метке (времени приёма) до разбора: запись старше окна хранения
 * пропускается (её смещение всё равно фиксируется — догонять её некуда, партиции уже удалены); запись дальше
 * допуска в будущем уходит в мёртвую очередь с причиной {@code FUTURE_TIMESTAMP}. Остальные записи разбираются:
 * отклонённые — в мёртвую очередь с причиной, принятые — в пакет записи. Поисковые ключи каждой записи —
 * объединение заголовков {@code tcs-searchable-attribute} и настроенных дополнительных ключей.
 *
 * <p>Пакет пишется одной транзакцией; ресурсы, свежие в {@link ResourceWriteCache}, из upsert'а исключаются, а
 * записанные хеши попадают в кеш только после коммита. Любой сбой — недоступная база, недоступная мёртвая
 * очередь — откатывает пакет целиком, и консьюмер повторяет его: ничего не теряется и не задваивается, потому
 * что запись идемпотентна.
 *
 * <p>Метод не трогает метрики: итог возвращается {@link IngestResult} через прокси транзакции, и счётчики
 * записывает слушатель уже после коммита — иначе повтор пакета после сбоя коммита задваивал бы их.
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
     * @return итог обработки; вызывающий записывает по нему метрики после коммита транзакции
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
        IngestBatch batch = withoutFreshResources(built.batch());
        writer.write(batch);
        // классификация и копия важных трейсов — в той же транзакции после обычной записи: текущий пакет
        // уже виден в обычных таблицах, а сбой копии откатывает пакет целиком
        ImportantCopyResult important = importantIngest.ingest(batch, now);
        recordWrittenResources(batch);
        return IngestResult.of(
                records.size(),
                batch,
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

    /** Убирает из upsert'а ресурсы, которые кеш считает свежими; строки спанов и атрибутов не меняются. */
    private IngestBatch withoutFreshResources(IngestBatch batch) {
        List<ResourceRow> stale = batch.resources().stream()
                .filter(row -> resourceCache.isStale(row.hash(), row.seenAt()))
                .toList();
        return new IngestBatch(stale, batch.spans(), batch.attributes());
    }

    private void recordWrittenResources(IngestBatch batch) {
        if (batch.resources().isEmpty()) {
            return;
        }
        Map<Long, Instant> written = new LinkedHashMap<>();
        batch.resources().forEach(row -> written.put(row.hash(), row.seenAt()));
        resourceCache.recordOnCommit(written);
    }
}
