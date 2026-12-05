package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Метаданные живого важного трейса: общий срок хранения и неизменяемые снимки совпавших правил. */
public record ImportantTraceMetadata(Instant expiresAt, List<MatchedRule> matchedRules) {

    public ImportantTraceMetadata {
        Objects.requireNonNull(expiresAt, "expiresAt");
        matchedRules = List.copyOf(matchedRules);
    }

    /** Идентификатор и имя правила на момент совпадения; имя не зависит от последующего удаления настройки. */
    public record MatchedRule(UUID ruleId, String ruleName) {

        public MatchedRule {
            Objects.requireNonNull(ruleId, "ruleId");
            Objects.requireNonNull(ruleName, "ruleName");
        }
    }
}
