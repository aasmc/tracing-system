package ru.aasmc.tracing.collector.ingest.important;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.persistence.ImportantCopyResult;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy.RuleMatch;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter.TraceStats;

/**
 * Догоняющее копирование (backfill) живых обычных трейсов под новые или изменённые правила важности. За один
 * вызов обрабатывается по одной ограниченной странице каждого отстающего правила, поэтому обычный приём не
 * блокируется надолго, а новая ревизия настроек в конце концов применяется целиком. Проход идемпотентен и
 * возобновляем: курсор — последний обработанный trace_id, а завершённость правила запоминается по его версии;
 * после перезапуска проход повторяется с начала без дублей благодаря естественным ключам.
 *
 * <p>Кандидаты и статистика читаются из живого ordinary OpenSearch ограниченными trace ID курсорами. Правила
 * обрабатываются последовательно по одной странице, без параллельного backfill и без материализации всех ID.
 * Состояние живёт в памяти. Production OpenSearch maintenance не открывает JDBC transaction и публикует курсор
 * после успешного chunk; legacy JDBC fixture может отложить публикацию до {@link TransactionSynchronization#afterCommit}.
 * Частично записанные OpenSearch copies восстанавливаются повтором той же страницы. Курсор привязан к версии правила:
 * изменение правила посреди прохода начинает сканирование сначала. Gauge {@code tcs.important.backfill.pending}
 * показывает число включённых правил, ещё не догнанных на текущей версии по последнему закоммиченному циклу.
 */
public class ImportantBackfill {

    private static final UUID FIRST_TRACE_ID = new UUID(0L, 0L);

    private final ImportantRulesCache rulesCache;
    private final ImportantTraceWriter writer;
    private final int batchSize;
    private final Map<UUID, Long> completedVersions = new ConcurrentHashMap<>();
    private final Map<UUID, Cursor> cursors = new ConcurrentHashMap<>();
    private final AtomicInteger pending = new AtomicInteger();

    public ImportantBackfill(
            ImportantRulesCache rulesCache, ImportantTraceWriter writer, int batchSize, MeterRegistry registry) {
        this.rulesCache = rulesCache;
        this.writer = writer;
        this.batchSize = batchSize;
        AtomicInteger pendingGauge = pending;
        Gauge.builder("tcs.important.backfill.pending", () -> pendingGauge.get())
                .register(registry);
    }

    /**
     * Обрабатывает по одной странице каждого отстающего правила. Вызывается из обслуживания под OpenSearch lease,
     * поэтому два экземпляра не догоняют одновременно. Правило с числом кандидатов
     * больше страницы догоняется за несколько циклов по курсору.
     *
     * @param now текущее время по часам приложения
     * @return суммарное число трейсов, обработанных на этих страницах
     */
    public int runChunk(Instant now) {
        ImportantRulesSnapshot snapshot = rulesCache.snapshot();
        List<ImportantTraceRule> behind = snapshot.rules().stream()
                .filter(rule -> !Objects.equals(completedVersions.get(rule.id()), rule.version()))
                .toList();
        List<Runnable> commitActions = new ArrayList<>();
        int processed = 0;
        for (ImportantTraceRule rule : behind) {
            processed += runRuleChunk(rule, now, commitActions);
        }
        commitActions.add(() -> pending.set(countBehind(snapshot)));
        publishAfterCommit(commitActions);
        return processed;
    }

    /** Число включённых правил, ещё не догнанных на текущей версии, — для тестов и диагностики. */
    public int pendingCount() {
        return pending.get();
    }

    /** Одна страница одного правила; изменения состояния складываются в {@code commitActions}. */
    private int runRuleChunk(ImportantTraceRule rule, Instant now, List<Runnable> commitActions) {
        Cursor cursor = cursors.get(rule.id());
        // курсор чужой версии не действует: изменённое правило сканируется с начала
        UUID after = cursor != null && cursor.version() == rule.version() ? cursor.afterTraceId() : FIRST_TRACE_ID;
        List<UUID> page = writer.findMatchingTraceIds(rule.criteria(), after, batchSize);
        if (page.isEmpty()) {
            commitActions.add(() -> complete(rule));
            return 0;
        }
        Map<UUID, TraceStats> stats = writer.findTraceStats(page);
        List<ImportantTraceCopy> copies = page.stream()
                .filter(stats::containsKey)
                .map(traceId -> {
                    TraceStats traceStats = stats.get(traceId);
                    return new ImportantTraceCopy(
                            traceId,
                            traceStats.firstReceivedAt(),
                            traceStats.lastReceivedAt(),
                            traceStats.hasErrors(),
                            List.of(new RuleMatch(
                                    rule.id(), rule.name(), rule.retention().expiresAt(traceStats.firstReceivedAt()))));
                })
                .toList();
        ImportantCopyResult result = writer.copyImportant(copies, now);
        commitActions.add(() -> cursors.put(rule.id(), new Cursor(rule.version(), page.getLast())));
        if (page.size() < batchSize) {
            commitActions.add(() -> complete(rule));
        }
        return result.traces();
    }

    private void complete(ImportantTraceRule rule) {
        completedVersions.put(rule.id(), rule.version());
        cursors.remove(rule.id());
    }

    private int countBehind(ImportantRulesSnapshot snapshot) {
        return (int) snapshot.rules().stream()
                .filter(candidate -> !Objects.equals(completedVersions.get(candidate.id()), candidate.version()))
                .count();
    }

    /** Публикует изменения состояния после коммита; вне транзакции — немедленно. */
    private static void publishAfterCommit(List<Runnable> actions) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    actions.forEach(Runnable::run);
                }
            });
        } else {
            actions.forEach(Runnable::run);
        }
    }

    /** Курсор keyset-пагинации одной версии правила. */
    private record Cursor(long version, UUID afterTraceId) {}
}
