package ru.aasmc.tracing.collector.opensearch.operation;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import org.opensearch.client.opensearch.OpenSearchClient;
import ru.aasmc.tracing.collector.opensearch.operation.OperationHttpClient.HttpResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Общий lease ordinary maintenance и operation projector. Захват и продление используют realtime GET + CAS, а каждый
 * успешный переход увеличивает fencing_token. Старый owner или token не может подтвердить destructive запись после
 * takeover, истечения lease или долгой stop-the-world паузы.
 */
public final class OpenSearchLeaseRepository {

    private static final int MAX_ATTEMPTS = 5;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final OperationHttpClient http;
    private final String index;

    /** Создаёт repository поверх общего versioned lease index. */
    public OpenSearchLeaseRepository(OpenSearchClient client, String prefix) {
        http = new OperationHttpClient(client);
        index = prefix + "-lease-v1";
    }

    /**
     * Захватывает новый lease или продлевает lease того же owner с новым token. Чужой неистёкший lease возвращает
     * empty. Серия CAS conflicts повторяется bounded, но никогда не превращается в запись без fencing.
     */
    public Optional<Lease> acquire(String name, String owner, Instant now, Duration duration) {
        requireDuration(duration);
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Snapshot current = get(name);
            if (current.isEmpty()) {
                Lease candidate = new Lease(name, owner, 1, now.plus(duration));
                HttpResult created = put(candidate, now, null);
                if (created.status() == 409) {
                    continue;
                }
                OperationHttpClient.require(created, "create lease", 201);
                return Optional.of(candidate);
            }
            LeaseDocument existing = current.orElseThrow().document();
            if (!existing.owner().equals(owner) && existing.lease().expiresAt().isAfter(now)) {
                return Optional.empty();
            }
            Lease candidate = new Lease(name, owner, existing.lease().fencingToken() + 1, now.plus(duration));
            HttpResult updated = put(candidate, now, current.orElseThrow());
            if (updated.status() == 409) {
                continue;
            }
            OperationHttpClient.require(updated, "acquire lease", 200);
            return Optional.of(candidate);
        }
        throw new IllegalStateException("Cannot acquire lease after repeated CAS conflicts: " + name);
    }

    /** Продлевает только точный owner/token до нового expiry и увеличивает token; expired lease не возобновляется. */
    public Optional<Lease> renew(Lease lease, Instant now, Duration duration) {
        requireDuration(duration);
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Snapshot current = get(lease.name());
            if (current.isEmpty()
                    || !matches(current.orElseThrow().document(), lease)
                    || !current.orElseThrow().document().lease().expiresAt().isAfter(now)) {
                return Optional.empty();
            }
            Lease candidate = new Lease(lease.name(), lease.owner(), lease.fencingToken() + 1, now.plus(duration));
            HttpResult updated = put(candidate, current.orElseThrow().document().acquiredAt(), current.orElseThrow());
            if (updated.status() == 409) {
                continue;
            }
            OperationHttpClient.require(updated, "renew lease", 200);
            return Optional.of(candidate);
        }
        throw new IllegalStateException("Cannot renew lease after repeated CAS conflicts: " + lease.name());
    }

    /**
     * Переводит lease в expired состояние CAS вместо удаления. Сохранённый fencing token используется следующим
     * acquire как история, поэтому release→reacquire строго увеличивает epoch, а released snapshot не проходит validate.
     */
    public boolean release(Lease lease, Instant now) {
        Snapshot current = get(lease.name());
        if (current.isEmpty() || !matches(current.orElseThrow().document(), lease)) {
            return false;
        }
        Lease released = new Lease(lease.name(), lease.owner(), lease.fencingToken(), now);
        HttpResult updated = put(released, current.orElseThrow().document().acquiredAt(), current.orElseThrow());
        if (updated.status() == 404 || updated.status() == 409) {
            return false;
        }
        OperationHttpClient.require(updated, "release lease", 200);
        return true;
    }

    /** Возвращает актуальный неистёкший lease owner без увеличения token; используется versioned work queue. */
    public Optional<Lease> current(String name, String owner, Instant now) {
        Snapshot current = get(name);
        if (current.isEmpty()) {
            return Optional.empty();
        }
        LeaseDocument document = current.orElseThrow().document();
        if (!document.owner().equals(owner) || !document.lease().expiresAt().isAfter(now)) {
            return Optional.empty();
        }
        return Optional.of(document.lease());
    }

    /** Требует realtime совпадения owner/token и неистёкшего expiry перед destructive или fenced записью. */
    public void validate(Lease lease, Instant now) {
        Snapshot current = get(lease.name());
        if (current.isEmpty()
                || !matches(current.orElseThrow().document(), lease)
                || !current.orElseThrow().document().lease().expiresAt().isAfter(now)) {
            throw new IllegalStateException("OpenSearch lease lost: owner, token or expiry changed");
        }
    }

    private Snapshot get(String name) {
        HttpResult response = http.request("GET", "/" + index + "/_doc/" + name, Map.of("realtime", "true"), null);
        if (response.status() == 404) {
            return Snapshot.empty();
        }
        OperationHttpClient.require(response, "read lease", 200);
        JsonNode source = response.body().get("_source");
        Lease lease = new Lease(
                name,
                source.get("owner").stringValue(),
                source.get("fencing_token").longValue(),
                Instant.parse(source.get("expires_at").stringValue()));
        LeaseDocument document =
                new LeaseDocument(lease, Instant.parse(source.get("acquired_at").stringValue()));
        return new Snapshot(
                document,
                response.body().get("_seq_no").longValue(),
                response.body().get("_primary_term").longValue());
    }

    private HttpResult put(Lease lease, Instant acquiredAt, Snapshot expected) {
        ObjectNode source = httpJson(lease, acquiredAt);
        Map<String, String> query = new HashMap<>();
        query.put("refresh", "wait_for");
        query.put("wait_for_active_shards", "1");
        if (expected == null) {
            query.put("op_type", "create");
        } else {
            query = casQuery(expected);
        }
        return http.request("PUT", "/" + index + "/_doc/" + lease.name(), query, source.toString());
    }

    private static ObjectNode httpJson(Lease lease, Instant acquiredAt) {
        ObjectNode source = JSON.createObjectNode();
        source.put("schema_version", 1);
        source.put("name", lease.name());
        source.put("owner", lease.owner());
        source.put("acquired_at", acquiredAt.toString());
        source.put("expires_at", lease.expiresAt().toString());
        source.put("fencing_token", lease.fencingToken());
        return source;
    }

    private static Map<String, String> casQuery(Snapshot expected) {
        Map<String, String> query = new HashMap<>();
        query.put("if_seq_no", Long.toString(expected.seqNo()));
        query.put("if_primary_term", Long.toString(expected.primaryTerm()));
        query.put("refresh", "wait_for");
        query.put("wait_for_active_shards", "1");
        return query;
    }

    private static boolean matches(LeaseDocument actual, Lease expected) {
        return actual.lease().name().equals(expected.name())
                && actual.owner().equals(expected.owner())
                && actual.lease().fencingToken() == expected.fencingToken();
    }

    private static void requireDuration(Duration duration) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException("OpenSearch lease duration must be positive");
        }
    }

    /** Поля lease, которые не входят в передаваемое между schedulers доказательство владения. */
    private record LeaseDocument(Lease lease, Instant acquiredAt) {
        private String owner() {
            return lease.owner();
        }
    }

    /** Realtime source и CAS-метаданные; пустой snapshot означает отсутствие именно документа lease. */
    private record Snapshot(LeaseDocument document, long seqNo, long primaryTerm) {
        private static Snapshot empty() {
            return new Snapshot(null, 0, 0);
        }

        private boolean isEmpty() {
            return document == null;
        }

        private Snapshot orElseThrow() {
            if (document == null) {
                throw new NoSuchElementException("lease snapshot is empty");
            }
            return this;
        }
    }

    /** Доказательство владения lease; монотонный token записывается в operation/work/checkpoint documents. */
    public record Lease(String name, String owner, long fencingToken, Instant expiresAt) {}
}
