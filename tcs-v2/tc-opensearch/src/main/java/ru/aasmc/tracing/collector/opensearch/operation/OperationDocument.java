package ru.aasmc.tracing.collector.opensearch.operation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.StoredOperation;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Полный operation document: агрегаты, members/correlations, important candidate и mergedInto tombstone. */
public record OperationDocument(
        UUID id,
        String definitionName,
        String definitionFingerprint,
        long generation,
        List<String> primaryValues,
        Instant startedAt,
        Instant endedAt,
        boolean hasErrors,
        boolean truncated,
        boolean partial,
        Instant updatedAt,
        @Nullable Instant importantExpiresAt,
        @Nullable UUID mergedInto,
        long fencingToken,
        List<Member> members,
        List<StoredCorrelation> correlations) {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public OperationDocument {
        primaryValues = List.copyOf(primaryValues);
        members = List.copyOf(members);
        correlations = List.copyOf(correlations);
    }

    /** Разбирает _source без потери nested correlation/member связей и timestamp точности date_nanos. */
    static OperationDocument fromJson(JsonNode source) {
        List<String> primaryValues = new ArrayList<>();
        source.get("primary_values").forEach(value -> primaryValues.add(value.stringValue()));
        List<Member> members = new ArrayList<>();
        source.get("members")
                .forEach(member -> members.add(new Member(
                        TraceId.parse(member.get("trace_id").stringValue()),
                        Instant.parse(member.get("trace_started_at").stringValue()),
                        member.get("has_errors").booleanValue(),
                        member.get("is_important").booleanValue())));
        List<StoredCorrelation> correlations = new ArrayList<>();
        source.get("correlations")
                .forEach(correlation -> correlations.add(new StoredCorrelation(
                        TraceId.parse(correlation.get("trace_id").stringValue()),
                        correlation.get("span_id").stringValue(),
                        Instant.parse(correlation.get("span_start").stringValue()),
                        correlation.get("definition_name").stringValue(),
                        correlation.get("key").stringValue(),
                        correlation.get("value").stringValue())));
        JsonNode important = source.get("important_expires_at");
        JsonNode merged = source.get("merged_into");
        return new OperationDocument(
                UUID.fromString(source.get("id").stringValue()),
                source.get("definition_name").stringValue(),
                source.get("definition_fingerprint").stringValue(),
                source.get("generation").longValue(),
                primaryValues,
                Instant.parse(source.get("started_at").stringValue()),
                Instant.parse(source.get("ended_at").stringValue()),
                source.get("has_errors").booleanValue(),
                source.get("truncated").booleanValue(),
                source.get("partial").booleanValue(),
                Instant.parse(source.get("updated_at").stringValue()),
                important == null || important.isNull() ? null : Instant.parse(important.stringValue()),
                merged == null || merged.isNull() ? null : UUID.fromString(merged.stringValue()),
                source.get("fencing_token").longValue(),
                members,
                correlations);
    }

    /** Сериализует полный снимок для CAS: update никогда не делает partial merge на сервере. */
    ObjectNode toJson() {
        ObjectNode source = JSON.createObjectNode();
        source.put("schema_version", 1);
        source.put("id", id.toString());
        source.put("definition_name", definitionName);
        source.put("definition_fingerprint", definitionFingerprint);
        source.put("generation", generation);
        ArrayNode primary = source.putArray("primary_values");
        primaryValues.forEach(primary::add);
        source.put("started_at", startedAt.toString());
        source.put("ended_at", endedAt.toString());
        source.put("has_errors", hasErrors);
        source.put("truncated", truncated);
        source.put("partial", partial);
        source.put("updated_at", updatedAt.toString());
        nullableInstant(source, "important_expires_at", importantExpiresAt);
        if (mergedInto == null) {
            source.putNull("merged_into");
        } else {
            source.put("merged_into", mergedInto.toString());
        }
        source.put("fencing_token", fencingToken);
        ArrayNode memberArray = source.putArray("members");
        members.forEach(member -> {
            ObjectNode item = memberArray.addObject();
            item.put("trace_id", member.traceId().toHex());
            item.put("trace_started_at", member.traceStartedAt().toString());
            item.put("has_errors", member.hasErrors());
            item.put("is_important", member.isImportant());
        });
        ArrayNode correlationArray = source.putArray("correlations");
        correlations.forEach(correlation -> {
            ObjectNode item = correlationArray.addObject();
            item.put("trace_id", correlation.traceId().toHex());
            item.put("span_id", correlation.spanId());
            item.put("span_start", correlation.spanStart().toString());
            item.put("definition_name", correlation.definitionName());
            item.put("key", correlation.key());
            item.put("value", correlation.value());
        });
        return source;
    }

    /** Возвращает API/dto проекцию без graph и tombstone metadata. */
    StoredOperation stored() {
        return new StoredOperation(
                id,
                definitionName,
                primaryValues,
                startedAt,
                endedAt,
                hasErrors,
                truncated,
                members.stream().map(Member::traceId).collect(Collectors.toUnmodifiableSet()));
    }

    /** Создаёт tombstone с сохранением доказательств merge и новым fencing token. */
    OperationDocument tombstone(UUID winner, Instant now, long token) {
        return new OperationDocument(
                id,
                definitionName,
                definitionFingerprint,
                generation,
                primaryValues,
                startedAt,
                endedAt,
                hasErrors,
                truncated,
                partial,
                now,
                importantExpiresAt,
                winner,
                token,
                members,
                correlations);
    }

    private static void nullableInstant(ObjectNode source, String field, @Nullable Instant value) {
        if (value == null) {
            source.putNull(field);
        } else {
            source.put(field, value.toString());
        }
    }

    /** Membership одного trace с его собственными error/important признаками. */
    public record Member(TraceId traceId, Instant traceStartedAt, boolean hasErrors, boolean isImportant) {}

    /** Correlation остаётся связанной с trace/span/key/value внутри одного nested документа. */
    public record StoredCorrelation(
            TraceId traceId, String spanId, Instant spanStart, String definitionName, String key, String value) {}
}
