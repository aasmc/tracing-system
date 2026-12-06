package ru.aasmc.tracing.collector.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.testinfra.JdbcProbe;

@PersistenceIT
class JdbcImportantOperationRepositoryIT {

    private static final Instant START = Instant.parse("2037-02-01T00:00:00Z");
    private static final Instant NOW = START.plus(Duration.ofHours(1));
    private static final Instant TO = NOW.plus(Duration.ofHours(1));
    private static final UUID POSITIVE_SIGNED_UUID = UUID.fromString("7fffffff-ffff-ffff-ffff-ffffffffffff");
    private static final UUID NEGATIVE_SIGNED_UUID = UUID.fromString("80000000-0000-0000-0000-000000000000");

    private final ImportantOperationRepository repository;
    private final List<UUID> operationIds = new ArrayList<>();
    private final List<UUID> traceIds = new ArrayList<>();

    JdbcImportantOperationRepositoryIT(ImportantOperationRepository repository) {
        this.repository = repository;
    }

    @AfterEach
    void cleanUp() {
        if (!operationIds.isEmpty()) {
            JdbcProbe.superuser()
                    .update("DELETE FROM tc.operation_instance WHERE id IN (:ids)", Map.of("ids", operationIds));
        }
        if (!traceIds.isEmpty()) {
            JdbcProbe.superuser()
                    .update("DELETE FROM tc.important_trace WHERE trace_id IN (:ids)", Map.of("ids", traceIds));
        }
    }

    @Test
    @DisplayName("важные операции используют стабильный keyset, definition/errorsOnly и живой registry expiry")
    void keysetFiltersAndExpiry() {
        StoredOperation first = operation(POSITIVE_SIGNED_UUID, "important.first", true, NOW.plus(Duration.ofDays(1)));
        StoredOperation second =
                operation(NEGATIVE_SIGNED_UUID, "important.second", false, NOW.plus(Duration.ofDays(1)));
        operation(UUID.randomUUID(), "important.first", true, NOW.minusSeconds(1));
        List<StoredOperation> expected = List.of(first, second).stream()
                .sorted(java.util.Comparator.comparing(
                        StoredOperation::id, java.util.Comparator.comparing(UUID::toString)))
                .toList();
        ImportantOperationFilter all = new ImportantOperationFilter(null, Instant.EPOCH, TO, false);

        List<StoredOperation> page1 = repository.search(all, NOW, 1);
        assertThat(page1).containsExactly(expected.getFirst());
        assertThat(page1.getFirst().primaryValues())
                .containsExactly("primary-" + expected.getFirst().id());
        assertThat(page1.getFirst().memberIds()).hasSize(1);
        List<StoredOperation> page2 = repository.search(
                all,
                NOW,
                new ImportantOperationPosition(
                        page1.getLast().startedAt(), page1.getLast().id()),
                1);
        assertThat(page2).containsExactly(expected.getLast());

        assertThat(repository.search(new ImportantOperationFilter(null, Instant.EPOCH, TO, true), NOW, 10))
                .extracting(StoredOperation::id)
                .containsExactly(first.id());
        assertThat(repository.search(
                        new ImportantOperationFilter("important.second", Instant.EPOCH, TO, false), NOW, 10))
                .extracting(StoredOperation::id)
                .containsExactly(second.id());
    }

    private StoredOperation operation(UUID operationId, String definition, boolean errors, Instant expiresAt) {
        UUID traceId = UUID.randomUUID();
        operationIds.add(operationId);
        traceIds.add(traceId);
        JdbcProbe.superuser()
                .update(
                        """
                INSERT INTO tc.operation_instance
                    (id, definition_name, primary_values, started_at, ended_at, has_errors, truncated, updated_at)
                VALUES (:id, :definition, :primaryValues::jsonb, :startedAt, :endedAt, :errors, false, :now)
                """,
                        Map.of(
                                "id",
                                operationId,
                                "definition",
                                definition,
                                "primaryValues",
                                "[\"primary-" + operationId + "\"]",
                                "startedAt",
                                Timestamp.from(START),
                                "endedAt",
                                Timestamp.from(START.plusSeconds(30)),
                                "errors",
                                errors,
                                "now",
                                Timestamp.from(NOW)));
        JdbcProbe.superuser()
                .update(
                        """
                INSERT INTO tc.operation_trace
                    (operation_id, trace_id, trace_started_at, has_errors, is_important)
                VALUES (:id, :traceId, :startedAt, :errors, true)
                """,
                        Map.of(
                                "id", operationId,
                                "traceId", traceId,
                                "startedAt", Timestamp.from(START),
                                "errors", errors));
        JdbcProbe.superuser()
                .update(
                        """
                INSERT INTO tc.important_trace
                    (trace_id, first_received_at, last_received_at, expires_at, has_errors, created_at, updated_at)
                VALUES (:traceId, :receivedAt, :receivedAt, :expiresAt, :errors, :now, :now)
                """,
                        Map.of(
                                "traceId", traceId,
                                "receivedAt", Timestamp.from(START),
                                "expiresAt", Timestamp.from(expiresAt),
                                "errors", errors,
                                "now", Timestamp.from(NOW)));
        return new StoredOperation(
                operationId,
                definition,
                List.of("primary-" + operationId),
                START,
                START.plusSeconds(30),
                errors,
                false,
                java.util.Set.of(TraceId.fromUuid(traceId)));
    }
}
