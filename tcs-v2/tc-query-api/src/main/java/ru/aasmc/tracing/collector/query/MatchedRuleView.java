package ru.aasmc.tracing.collector.query;

import java.util.Objects;
import java.util.UUID;

/** Идентификатор и историческое имя правила, по которому трейс стал важным. */
public record MatchedRuleView(UUID ruleId, String ruleName) {

    public MatchedRuleView {
        Objects.requireNonNull(ruleId, "ruleId");
        Objects.requireNonNull(ruleName, "ruleName");
    }
}
