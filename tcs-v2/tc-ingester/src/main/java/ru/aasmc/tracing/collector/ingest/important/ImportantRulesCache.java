package ru.aasmc.tracing.collector.ingest.important;

import java.util.List;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.persistence.ImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.RuntimeSettingsRevisionRepository;

/**
 * Кэш правил важности с перезагрузкой по ревизии настроек. Чтение ревизии — дешёвый запрос одной строки,
 * поэтому он выполняется на каждый пакет; полная перезагрузка правил — только при её смене. Снимок
 * иммутабелен и публикуется через {@code volatile}, поэтому потоки слушателя и обслуживания видят согласованное
 * состояние без блокировок на чтении.
 *
 * <p>Согласованность снимка при READ COMMITTED: ревизия читается до и после загрузки правил, и загрузка
 * повторяется, пока ревизия не стабилизируется. A2 изменяет правила и ревизию одной транзакцией, поэтому
 * любая конкурентная мутация посреди чтения (в том числе между родителем и критериями правила) обнаруживается
 * по смене ревизии. Если ревизия не стабилизируется за несколько попыток, загрузка падает — пакет повторится,
 * а не обработается по несогласованному снимку.
 */
public class ImportantRulesCache {

    /** Число попыток согласованной загрузки, прежде чем сдаться и дать пакету повториться. */
    private static final int MAX_LOAD_ATTEMPTS = 3;

    private final ImportantRuleRepository rules;
    private final RuntimeSettingsRevisionRepository revision;
    private volatile ImportantRulesSnapshot current;

    public ImportantRulesCache(ImportantRuleRepository rules, RuntimeSettingsRevisionRepository revision) {
        this.rules = rules;
        this.revision = revision;
    }

    /**
     * Актуальный снимок правил. Вызывается в транзакции пакета, поэтому ревизия и правила читаются
     * согласованно с остальной работой пакета.
     */
    public ImportantRulesSnapshot snapshot() {
        long revisionNow = revision.current();
        ImportantRulesSnapshot snap = current;
        if (snap != null && snap.revision() == revisionNow) {
            return snap;
        }
        synchronized (this) {
            snap = current;
            if (snap != null && snap.revision() == revisionNow) {
                return snap;
            }
            return loadConsistent();
        }
    }

    private ImportantRulesSnapshot loadConsistent() {
        for (int attempt = 0; attempt < MAX_LOAD_ATTEMPTS; attempt++) {
            long before = revision.current();
            List<ImportantTraceRule> enabled =
                    rules.findAll().stream().filter(ImportantTraceRule::enabled).toList();
            long after = revision.current();
            if (before == after) {
                ImportantRulesSnapshot snap = new ImportantRulesSnapshot(after, enabled);
                current = snap;
                return snap;
            }
        }
        throw new IllegalStateException("important rules keep changing during snapshot load");
    }
}
