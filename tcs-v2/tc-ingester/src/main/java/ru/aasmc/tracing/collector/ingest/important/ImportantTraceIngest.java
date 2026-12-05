package ru.aasmc.tracing.collector.ingest.important;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.persistence.ImportantCopyResult;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy.RuleMatch;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter.TraceStats;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.persistence.SpanRow;

/**
 * Классификация и копирование важных трейсов в транзакции обычного пакета — после записи обычных строк,
 * поэтому копия атомарна с ними и текущий пакет уже виден в обычных таблицах. В копирование попадают трейсы
 * с новым совпадением по снимку правил и трейсы, которые уже важны и не истекли: поздние спаны копируются,
 * даже когда их правило давно отключено.
 *
 * <p>Статистика трейса (первый и последний приём, признак ошибки) читается по полному трейсу из
 * ordinary-таблиц, а не по спанам текущего пакета: первое совпадение может прийти поздним спаном, когда
 * ранние спаны уже лежат в хранилище, — срок отсчитывается от их первого приёма, а ошибка раннего спана
 * липнет к реестру.
 */
public class ImportantTraceIngest {

    private final ImportantRulesCache rulesCache;
    private final ImportantTraceClassifier classifier;
    private final ImportantTraceWriter writer;

    public ImportantTraceIngest(
            ImportantRulesCache rulesCache, ImportantTraceClassifier classifier, ImportantTraceWriter writer) {
        this.rulesCache = rulesCache;
        this.classifier = classifier;
        this.writer = writer;
    }

    /**
     * Классифицирует пакет и копирует важные трейсы.
     *
     * @param batch записанный обычный пакет
     * @param now текущее время по часам приложения
     * @return число обработанных трейсов и вставленных спанов для метрик после коммита
     */
    public ImportantCopyResult ingest(IngestBatch batch, Instant now) {
        if (batch.spans().isEmpty()) {
            return ImportantCopyResult.EMPTY;
        }
        ImportantRulesSnapshot snapshot = rulesCache.snapshot();
        Map<UUID, List<ImportantTraceRule>> matched = classifier.classify(batch.attributes(), snapshot.rules());
        Set<UUID> batchTraceIds = new LinkedHashSet<>();
        for (SpanRow span : batch.spans()) {
            batchTraceIds.add(span.traceId());
        }
        Set<UUID> copySet = new LinkedHashSet<>(matched.keySet());
        Map<UUID, Instant> alreadyImportant = writer.findUnexpiredTraceFirstReceived(batchTraceIds, now);
        copySet.addAll(alreadyImportant.keySet());
        if (copySet.isEmpty()) {
            return ImportantCopyResult.EMPTY;
        }
        Map<UUID, TraceStats> stats = writer.findTraceStats(copySet);
        List<ImportantTraceCopy> copies = new ArrayList<>(copySet.size());
        for (UUID traceId : copySet) {
            TraceStats traceStats = stats.get(traceId);
            if (traceStats == null) {
                // недостижимо: каждый трейс copySet имеет хотя бы один спан в только что записанном пакете
                throw new IllegalStateException("no live spans for important trace " + traceId);
            }
            // первый приём уже важного трейса — из реестра: ordinary-строки ранних спанов могли уже
            // удалиться часовым retention, и живые stats показывают только поздний спан
            Instant firstReceivedAt = alreadyImportant.getOrDefault(traceId, traceStats.firstReceivedAt());
            List<RuleMatch> matches = matched.getOrDefault(traceId, List.of()).stream()
                    .map(rule -> new RuleMatch(
                            rule.id(), rule.name(), rule.retention().expiresAt(firstReceivedAt)))
                    .toList();
            copies.add(new ImportantTraceCopy(
                    traceId, firstReceivedAt, traceStats.lastReceivedAt(), traceStats.hasErrors(), matches));
        }
        return writer.copyImportant(copies, now);
    }
}
