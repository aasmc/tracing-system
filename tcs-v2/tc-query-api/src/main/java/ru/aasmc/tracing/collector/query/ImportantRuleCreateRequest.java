package ru.aasmc.tracing.collector.query;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Данные создания правила важности; retention передаётся длительностью ISO-8601. */
public record ImportantRuleCreateRequest(
        String name,
        Duration retention,
        boolean enabled,
        @Nullable List<AttributeCriterion> criteria) {

    public ImportantRuleCreateRequest {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(retention, "retention");
        criteria = criteria == null ? List.of() : List.copyOf(criteria);
    }
}
