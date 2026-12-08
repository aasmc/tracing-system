package ru.aasmc.tracing.collector.query;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchAnalyticsRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import ru.aasmc.tracing.collector.persistence.AnalyticsAggregate;
import ru.aasmc.tracing.collector.persistence.AnalyticsGroup;
import ru.aasmc.tracing.collector.persistence.AnalyticsRepository;
import ru.aasmc.tracing.collector.persistence.AnalyticsWindow;
import ru.aasmc.tracing.collector.persistence.JdbcAnalyticsRepository;
import ru.aasmc.tracing.collector.persistence.JdbcAnalyticsRepository.OperationMember;

/**
 * Разделяет analytics по владельцам данных: trace methods и autocomplete делегируются OpenSearch, operation methods —
 * существующему JDBC projection adapter до Phase6. Критерии и групповые значения разрешаются страницами OpenSearch,
 * после чего scalar/membership вычисляются JDBC projection. Dual write и чтение ordinary tables нигде не нужны;
 * session-aware trace и operation methods используют общую PIT всего бизнес-ответа.
 */
final class DelegatingAnalyticsRepository implements AnalyticsRepository {

    private static final int CRITERIA_PAGE_SIZE = 1_000;
    private static final int GROUPS_LIMIT = 21;

    private final OpenSearchAnalyticsRepository openSearch;
    private final JdbcAnalyticsRepository operations;
    private final OpenSearchOperationCriteria operationCriteria;

    DelegatingAnalyticsRepository(
            OpenSearchAnalyticsRepository openSearch,
            JdbcAnalyticsRepository operations,
            OpenSearchOperationCriteria operationCriteria) {
        this.openSearch = openSearch;
        this.operations = operations;
        this.operationCriteria = operationCriteria;
    }

    @Override
    public AnalyticsAggregate traces(AnalyticsWindow window, List<KeyValue> criteria) {
        return openSearch.traces(window, criteria);
    }

    /** Делегирует scalar trace analytics в уже открытую PIT. */
    AnalyticsAggregate traces(OpenSearchReadSession session, AnalyticsWindow window, List<KeyValue> criteria) {
        return openSearch.traces(session, window, criteria);
    }

    @Override
    public List<AnalyticsGroup> traceGroups(AnalyticsWindow window, List<KeyValue> criteria, String groupByKey) {
        return openSearch.traceGroups(window, criteria, groupByKey);
    }

    /** Делегирует grouped trace analytics в уже открытую PIT. */
    List<AnalyticsGroup> traceGroups(
            OpenSearchReadSession session, AnalyticsWindow window, List<KeyValue> criteria, String groupByKey) {
        return openSearch.traceGroups(session, window, criteria, groupByKey);
    }

    @Override
    public AnalyticsAggregate operations(
            AnalyticsWindow window, List<KeyValue> criteria, @Nullable String definitionName) {
        try (OpenSearchReadSession session = operationCriteria.open()) {
            return operations(session, window, criteria, definitionName);
        }
    }

    /** Вычисляет operation scalar в PIT, которой владеет AnalyticsService. */
    AnalyticsAggregate operations(
            OpenSearchReadSession session,
            AnalyticsWindow window,
            List<KeyValue> criteria,
            @Nullable String definitionName) {
        if (criteria.isEmpty()) {
            return operations.operations(window, criteria, definitionName);
        }
        long count = 0;
        long errors = 0;
        TraceId after = null;
        while (true) {
            List<TraceId> traceIds = operationCriteria.matchingPage(session, window, criteria, after);
            if (traceIds.isEmpty()) {
                return new AnalyticsAggregate(count, errors);
            }
            AnalyticsAggregate page = operations.operationsForTraces(
                    definitionName, traceIds.stream().map(TraceId::toUuid).toList());
            count += page.count();
            errors += page.errorCount();
            if (traceIds.size() < CRITERIA_PAGE_SIZE) {
                return new AnalyticsAggregate(count, errors);
            }
            after = traceIds.getLast();
        }
    }

    @Override
    public List<AnalyticsGroup> operationGroups(
            AnalyticsWindow window, List<KeyValue> criteria, @Nullable String definitionName, String groupByKey) {
        try (OpenSearchReadSession session = operationCriteria.open()) {
            return operationGroups(session, window, criteria, definitionName, groupByKey);
        }
    }

    /** Вычисляет operation groups в PIT, которой владеет AnalyticsService. */
    List<AnalyticsGroup> operationGroups(
            OpenSearchReadSession session,
            AnalyticsWindow window,
            List<KeyValue> criteria,
            @Nullable String definitionName,
            String groupByKey) {
        Map<OperationGroupKey, Boolean> matched = new HashMap<>();
        if (criteria.isEmpty()) {
            collectGroupMatches(
                    session, operations.operationMembers(window, definitionName), window, groupByKey, matched);
        } else {
            TraceId after = null;
            while (true) {
                List<TraceId> traceIds = operationCriteria.matchingPage(session, window, criteria, after);
                if (traceIds.isEmpty()) {
                    break;
                }
                collectGroupMatches(
                        session,
                        operations.operationMembersForTraces(
                                definitionName,
                                traceIds.stream().map(TraceId::toUuid).toList()),
                        window,
                        groupByKey,
                        matched);
                if (traceIds.size() < CRITERIA_PAGE_SIZE) {
                    break;
                }
                after = traceIds.getLast();
            }
        }
        Map<String, long[]> groups = new HashMap<>();
        matched.forEach((key, hasErrors) -> {
            long[] aggregate = groups.computeIfAbsent(key.value(), ignored -> new long[2]);
            aggregate[0]++;
            if (hasErrors) {
                aggregate[1]++;
            }
        });
        return groups.entrySet().stream()
                .map(entry -> new AnalyticsGroup(entry.getKey(), entry.getValue()[0], entry.getValue()[1]))
                .sorted(Comparator.comparing(AnalyticsGroup::count).reversed().thenComparing(AnalyticsGroup::value))
                .limit(GROUPS_LIMIT)
                .toList();
    }

    private void collectGroupMatches(
            OpenSearchReadSession session,
            List<OperationMember> members,
            AnalyticsWindow window,
            String groupByKey,
            Map<OperationGroupKey, Boolean> matched) {
        Map<UUID, List<OperationMember>> byTrace = new HashMap<>();
        members.forEach(member -> byTrace.computeIfAbsent(member.traceId(), ignored -> new ArrayList<>())
                .add(member));
        List<TraceId> traceIds =
                byTrace.keySet().stream().map(TraceId::fromUuid).toList();
        for (Correlation correlation : operationCriteria.groupValues(session, window, traceIds, groupByKey)) {
            for (OperationMember member :
                    byTrace.getOrDefault(correlation.traceId().toUuid(), List.of())) {
                matched.merge(
                        new OperationGroupKey(member.operationId(), correlation.value()),
                        member.hasErrors(),
                        (left, right) -> left || right);
            }
        }
    }

    private record OperationGroupKey(UUID operationId, String value) {}

    @Override
    public List<String> attributeValues(String key, String prefix, int limit) {
        return openSearch.attributeValues(key, prefix, limit);
    }
}
