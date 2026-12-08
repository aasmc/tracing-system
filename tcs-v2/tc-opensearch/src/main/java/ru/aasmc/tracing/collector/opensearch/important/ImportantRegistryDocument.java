package ru.aasmc.tracing.collector.opensearch.important;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadata;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Документ единственного per-trace registry и его неизменяемые снимки совпавших правил. */
final class ImportantRegistryDocument {

    static final String LIVE = "LIVE";
    static final String DELETING = "DELETING";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final TraceId traceId;
    private final Instant firstReceivedAt;
    private final Instant lastReceivedAt;
    private final Instant expiresAt;
    private final boolean hasErrors;
    private final String state;
    private final Instant createdAt;
    private final Instant updatedAt;
    private final @Nullable Instant deletingSince;
    private final long deletionFencingToken;
    private final List<RuleSnapshot> rules;

    ImportantRegistryDocument(
            TraceId traceId,
            Instant firstReceivedAt,
            Instant lastReceivedAt,
            Instant expiresAt,
            boolean hasErrors,
            String state,
            Instant createdAt,
            Instant updatedAt,
            @Nullable Instant deletingSince,
            long deletionFencingToken,
            List<RuleSnapshot> rules) {
        this.traceId = traceId;
        this.firstReceivedAt = firstReceivedAt;
        this.lastReceivedAt = lastReceivedAt;
        this.expiresAt = expiresAt;
        this.hasErrors = hasErrors;
        this.state = state;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.deletingSince = deletingSince;
        this.deletionFencingToken = deletionFencingToken;
        this.rules = List.copyOf(rules);
    }

    /** Создаёт LIVE registry для первого совпадения; срок — максимум среди новых правил. */
    static ImportantRegistryDocument create(ImportantTraceCopy copy, Instant now) {
        if (copy.matches().isEmpty()) {
            throw new IllegalArgumentException("New important trace requires at least one rule match");
        }
        Instant expiresAt = copy.matches().stream()
                .map(ImportantTraceCopy.RuleMatch::expiresAt)
                .max(Instant::compareTo)
                .orElseThrow();
        return new ImportantRegistryDocument(
                TraceId.fromUuid(copy.traceId()),
                copy.firstReceivedAt(),
                copy.lastReceivedAt(),
                expiresAt,
                copy.hasErrors(),
                LIVE,
                now,
                now,
                null,
                0,
                snapshots(copy.matches(), now));
    }

    /** Разбирает realtime _source и проверяет обязательные поля состояния конструктором доменных значений. */
    static ImportantRegistryDocument fromJson(JsonNode source) {
        List<RuleSnapshot> rules = new ArrayList<>();
        source.get("rule_matches")
                .forEach(match -> rules.add(new RuleSnapshot(
                        UUID.fromString(match.get("rule_id").stringValue()),
                        match.get("rule_name").stringValue(),
                        Instant.parse(match.get("matched_at").stringValue()),
                        Instant.parse(match.get("expires_at").stringValue()))));
        JsonNode deletingSince = source.get("deleting_since");
        JsonNode token = source.get("deletion_fencing_token");
        return new ImportantRegistryDocument(
                TraceId.parse(source.get("trace_id").stringValue()),
                Instant.parse(source.get("first_received_at").stringValue()),
                Instant.parse(source.get("last_received_at").stringValue()),
                Instant.parse(source.get("expires_at").stringValue()),
                source.get("has_errors").booleanValue(),
                source.get("state").stringValue(),
                Instant.parse(source.get("created_at").stringValue()),
                Instant.parse(source.get("updated_at").stringValue()),
                deletingSince == null || deletingSince.isNull() ? null : Instant.parse(deletingSince.stringValue()),
                token == null ? 0 : token.longValue(),
                rules);
    }

    /** Объединяет batch с прежним realtime registry; повтор правила никогда не продлевает срок. */
    ImportantRegistryDocument merge(ImportantTraceCopy copy, Instant now) {
        Map<UUID, RuleSnapshot> mergedRules = new LinkedHashMap<>();
        rules.forEach(rule -> mergedRules.put(rule.ruleId(), rule));
        List<RuleSnapshot> added = snapshots(copy.matches(), now).stream()
                .filter(rule -> !mergedRules.containsKey(rule.ruleId()))
                .toList();
        added.forEach(rule -> mergedRules.put(rule.ruleId(), rule));
        Instant extended = added.stream()
                .map(RuleSnapshot::expiresAt)
                .max(Instant::compareTo)
                .filter(expiry -> expiry.isAfter(expiresAt))
                .orElse(expiresAt);
        return new ImportantRegistryDocument(
                traceId,
                firstReceivedAt.isBefore(copy.firstReceivedAt()) ? firstReceivedAt : copy.firstReceivedAt(),
                lastReceivedAt.isAfter(copy.lastReceivedAt()) ? lastReceivedAt : copy.lastReceivedAt(),
                extended,
                hasErrors || copy.hasErrors(),
                LIVE,
                createdAt,
                now,
                null,
                0,
                mergedRules.values().stream()
                        .sorted(Comparator.comparing(rule -> rule.ruleId().toString()))
                        .toList());
    }

    /** Переводит expired registry в DELETING с уникальным token, сохраняя доказательство для последнего CAS. */
    ImportantRegistryDocument deleting(Instant now, long token) {
        if (token == 0) {
            throw new IllegalArgumentException("Deletion fencing token must be non-zero");
        }
        return new ImportantRegistryDocument(
                traceId,
                firstReceivedAt,
                lastReceivedAt,
                expiresAt,
                hasErrors,
                DELETING,
                createdAt,
                now,
                now,
                token,
                rules);
    }

    /** Сериализует registry в strict mapping и вычисляет hash содержимого без технических seq/term полей. */
    ObjectNode toJson() {
        ObjectNode source = JSON.createObjectNode();
        source.put("schema_version", 1);
        source.put("trace_id", traceId.toHex());
        source.put("first_received_at", firstReceivedAt.toString());
        source.put("last_received_at", lastReceivedAt.toString());
        source.put("expires_at", expiresAt.toString());
        source.put("has_errors", hasErrors);
        source.put("state", state);
        source.put("created_at", createdAt.toString());
        source.put("updated_at", updatedAt.toString());
        if (deletingSince != null) {
            source.put("deleting_since", deletingSince.toString());
        }
        source.put("deletion_fencing_token", deletionFencingToken);
        var matches = source.putArray("rule_matches");
        rules.forEach(rule -> {
            var match = matches.addObject();
            match.put("rule_id", rule.ruleId().toString());
            match.put("rule_name", rule.ruleName());
            match.put("matched_at", rule.matchedAt().toString());
            match.put("expires_at", rule.expiresAt().toString());
        });
        source.put("content_hash", hash(source));
        return source;
    }

    /** Возвращает API-метаданные только из сохранённых snapshots, не обращаясь к текущим настройкам правил. */
    ImportantTraceMetadata metadata() {
        return new ImportantTraceMetadata(
                expiresAt,
                rules.stream()
                        .map(rule -> new ImportantTraceMetadata.MatchedRule(rule.ruleId(), rule.ruleName()))
                        .toList());
    }

    TraceId traceId() {
        return traceId;
    }

    Instant firstReceivedAt() {
        return firstReceivedAt;
    }

    Instant lastReceivedAt() {
        return lastReceivedAt;
    }

    Instant expiresAt() {
        return expiresAt;
    }

    boolean hasErrors() {
        return hasErrors;
    }

    String state() {
        return state;
    }

    long deletionFencingToken() {
        return deletionFencingToken;
    }

    boolean liveAt(Instant now) {
        return LIVE.equals(state) && expiresAt.isAfter(now);
    }

    private static List<RuleSnapshot> snapshots(List<ImportantTraceCopy.RuleMatch> matches, Instant now) {
        return matches.stream()
                .map(match -> new RuleSnapshot(match.ruleId(), match.ruleName(), now, match.expiresAt()))
                .toList();
    }

    private static String hash(ObjectNode source) {
        ObjectNode canonical = source.deepCopy();
        canonical.remove("content_hash");
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Every Java runtime provides SHA-256", exception);
        }
    }

    /** Точный снимок одного правила; изменение retention настройки задним числом его не меняет. */
    record RuleSnapshot(UUID ruleId, String ruleName, Instant matchedAt, Instant expiresAt) {}
}
