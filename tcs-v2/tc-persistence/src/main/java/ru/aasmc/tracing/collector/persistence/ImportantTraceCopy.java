package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Одна строка копирования важного трейса: статистика трейса по текущему пакету (или по обычным таблицам при
 * backfill) и совпавшие правила. Список совпадений пуст, когда трейс уже важный и новых совпадений нет, —
 * тогда срок хранения не меняется.
 *
 * @param traceId идентификатор трейса
 * @param firstReceivedAt самое раннее время приёма среди известных спанов трейса
 * @param lastReceivedAt самое позднее время приёма среди спанов текущего пакета
 * @param hasErrors есть ли в пакете спан со статусом ERROR; в реестре значение только липнет к {@code true}
 * @param matches совпавшие правила с их сроками от {@code firstReceivedAt}; пусто для уже важного трейса
 */
public record ImportantTraceCopy(
        UUID traceId, Instant firstReceivedAt, Instant lastReceivedAt, boolean hasErrors, List<RuleMatch> matches) {

    public ImportantTraceCopy {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(firstReceivedAt, "firstReceivedAt");
        Objects.requireNonNull(lastReceivedAt, "lastReceivedAt");
        matches = List.copyOf(matches);
        if (lastReceivedAt.isBefore(firstReceivedAt)) {
            throw new IllegalArgumentException("lastReceivedAt must not precede firstReceivedAt");
        }
    }

    /**
     * Совпадение трейса с правилом: снимок имени и срок из правила, поэтому удаление настройки не трогает
     * уже записанное.
     *
     * @param ruleId идентификатор правила
     * @param ruleName имя правила на момент совпадения
     * @param expiresAt срок хранения трейса по этому правилу от первого времени приёма
     */
    public record RuleMatch(UUID ruleId, String ruleName, Instant expiresAt) {

        public RuleMatch {
            Objects.requireNonNull(ruleId, "ruleId");
            Objects.requireNonNull(ruleName, "ruleName");
            Objects.requireNonNull(expiresAt, "expiresAt");
        }
    }
}
