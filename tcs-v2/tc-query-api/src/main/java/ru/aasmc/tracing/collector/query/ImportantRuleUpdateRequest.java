package ru.aasmc.tracing.collector.query;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Полная замена правила важности с явной ожидаемой версией. */
public record ImportantRuleUpdateRequest(
        String name,
        Duration retention,
        boolean enabled,
        long version,
        @Nullable List<AttributeCriterion> criteria) {

    public ImportantRuleUpdateRequest {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(retention, "retention");
        criteria = criteria == null ? List.of() : List.copyOf(criteria);
    }
}
