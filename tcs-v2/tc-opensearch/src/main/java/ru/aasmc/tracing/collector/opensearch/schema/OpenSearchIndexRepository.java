package ru.aasmc.tracing.collector.opensearch.schema;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.generic.Requests;
import org.opensearch.client.opensearch.generic.Response;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames.Bucket;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.NullNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Низкоуровневые операции ordinary retention: canonical buckets, read aliases и CAS lease в permanent lease index.
 * Repository не вычисляет retention boundary и не знает о important indices; вызывающий maintainer передаёт уже
 * проверенные временные границы. Все имена buckets повторно разбираются через {@link IndexNames}, поэтому wildcard
 * никогда не превращается в право удалить посторонний или permanent index.
 *
 * <p>Lease хранится как документ {@code ordinary-retention} с owner, expiry и монотонным fencing_token. Первое
 * получение выполняется create, продление/захват после expiry — CAS по seq_no/primary_term. Каждый destructive
 * delete обязан непосредственно перед собой вызвать {@link #validateLease}; чужой owner, другой token или истёкший
 * expiry останавливают удаление.
 */
public final class OpenSearchIndexRepository {

    /** Имя единственного lease-документа ordinary destructive maintenance в permanent lease index. */
    public static final String ORDINARY_LEASE_NAME = "ordinary-retention";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int LEASE_ATTEMPTS = 3;

    private final OpenSearchClient client;
    private final String prefix;

    /**
     * Создаёт repository для одного versioned namespace.
     *
     * @param client client административных и realtime вызовов
     * @param prefix lowercase префикс, уже проверенный schema provisioner
     */
    public OpenSearchIndexRepository(OpenSearchClient client, String prefix) {
        this.client = Objects.requireNonNull(client, "client");
        this.prefix = Objects.requireNonNull(prefix, "prefix");
    }

    /**
     * Идемпотентно обеспечивает каждый десятиминутный bucket, пересекающий {@code [from, until]}. Верхняя точка
     * включается, чтобы покрытие {@code coverUntil} не зависело от того, попала она точно на границу или внутрь
     * bucket. Создание ожидает один active shard и никогда не использует alias/auto-create.
     *
     * @param family ordinary family: span, attribute или resource
     * @param from самая ранняя допустимая lower boundary; expired buckets сюда не передаются
     * @param until момент, который должен быть покрыт
     */
    public void ensureBuckets(String family, Instant from, Instant until) {
        String indexPrefix = indexPrefix(family);
        Instant cursor = IndexNames.bucket(indexPrefix, from).lowerBound();
        Instant last = IndexNames.bucket(indexPrefix, until).lowerBound();
        while (!cursor.isAfter(last)) {
            String index = IndexNames.bucket(indexPrefix, cursor).name();
            HttpResult existing = request("HEAD", "/" + index, Map.of(), null);
            if (existing.status() == 404) {
                HttpResult created = request("PUT", "/" + index, Map.of("wait_for_active_shards", "1"), "{}");
                requireStatus(created, "create ordinary bucket", 200);
                requireAcknowledged(created.body(), "create ordinary bucket");
            } else {
                requireStatus(existing, "check ordinary bucket", 200);
            }
            cursor = cursor.plus(IndexNames.BUCKET_DURATION);
        }
    }

    /**
     * Возвращает canonical buckets только указанного ordinary family в лексикографическом порядке имён, совпадающем
     * с порядком UTC-времени. Неканоническое имя внутри versioned namespace является ошибкой, а не удаляемым input.
     *
     * @param family ordinary family
     * @return отсортированный неизменяемый набор bucket descriptors
     */
    public Set<Bucket> ordinaryBuckets(String family) {
        String indexPrefix = indexPrefix(family);
        JsonNode response = request(
                        "GET", "/_cat/indices/" + indexPrefix + "*", Map.of("format", "json", "h", "index"), null)
                .body();
        Set<Bucket> result = new TreeSet<>((left, right) -> left.name().compareTo(right.name()));
        for (JsonNode item : response) {
            result.add(IndexNames.parseBucket(indexPrefix, item.get("index").stringValue()));
        }
        return Collections.unmodifiableSet(result);
    }

    /**
     * Атомарно приводит один read alias к ожидаемому набору concrete buckets. Сначала формируются remove действия,
     * затем add; весь diff выполняется одним _aliases request. Сами indices этот метод никогда не удаляет.
     *
     * @param family ordinary family
     * @param expected buckets, которые должны остаться доступны для чтения
     */
    public void reconcileReadAlias(String family, Set<String> expected) {
        String alias = prefix + "-" + family + "-read-v1";
        HttpResult response = request("GET", "/_alias/" + alias, Map.of(), null);
        Set<String> current = new TreeSet<>();
        if (response.status() == 200) {
            response.body().properties().forEach(entry -> current.add(entry.getKey()));
        } else {
            requireStatus(response, "read ordinary alias", 404);
        }
        Set<String> removals = new TreeSet<>(current);
        removals.removeAll(expected);
        Set<String> additions = new TreeSet<>(expected);
        additions.removeAll(current);
        if (removals.isEmpty() && additions.isEmpty()) {
            return;
        }
        ObjectNode body = JSON.createObjectNode();
        ArrayNode actions = body.putArray("actions");
        removals.forEach(index -> aliasAction(actions, "remove", index, alias));
        additions.forEach(index -> aliasAction(actions, "add", index, alias));
        HttpResult update = request("POST", "/_aliases", Map.of(), body.toString());
        requireStatus(update, "reconcile ordinary alias", 200);
        requireAcknowledged(update.body(), "reconcile ordinary alias");
    }

    /**
     * Удаляет один ранее разобранный concrete bucket. Повтор после частичного сбоя безопасен: 404 считается уже
     * выполненным удалением. Другие статусы и неподтверждённый acknowledged являются ошибкой.
     *
     * @param bucket canonical ordinary bucket, не permanent index и не wildcard
     * @return {@code true}, если этот вызов удалил существовавший index; {@code false}, если его уже не было
     */
    public boolean deleteBucket(Bucket bucket) {
        IndexNames.parseBucket(indexPrefix(bucketFamily(bucket)), bucket.name());
        HttpResult response = request("DELETE", "/" + bucket.name(), Map.of(), null);
        if (response.status() == 404) {
            return false;
        }
        requireStatus(response, "delete ordinary bucket", 200);
        requireAcknowledged(response.body(), "delete ordinary bucket");
        return true;
    }

    /**
     * Возвращает минимальное покрытие среди трёх ordinary families: max upperBound каждого family, затем минимум.
     * Если хотя бы одно family не имеет buckets, покрытие отсутствует. Минимум не позволяет span-only coverage
     * скрыть отставание attribute/resource.
     *
     * @param families ordinary families, обычно span/attribute/resource
     * @return общее coveredUntil или empty при неполном покрытии
     */
    public Optional<Instant> coveredUntil(List<String> families) {
        Instant common = null;
        for (String family : families) {
            Optional<Instant> familyCoverage =
                    ordinaryBuckets(family).stream().map(Bucket::upperBound).max(Instant::compareTo);
            if (familyCoverage.isEmpty()) {
                return Optional.empty();
            }
            Instant value = familyCoverage.orElseThrow();
            common = common == null || value.isBefore(common) ? value : common;
        }
        return Optional.ofNullable(common);
    }

    /**
     * Получает или продлевает lease с новым монотонным token. Чужой неистёкший lease возвращает empty и не
     * перезаписывается. CAS conflict повторяется ограниченное число раз; после этого цикл maintenance считается
     * несостоявшимся, а не выполняется без fencing.
     *
     * @param owner стабильный идентификатор этого ingester instance
     * @param now текущее UTC-время
     * @param leaseDuration положительный срок действия lease
     * @return acquired lease либо empty, если владелец другого активного lease ещё не истёк
     */
    public Optional<Lease> acquireLease(String owner, Instant now, Duration leaseDuration) {
        for (int attempt = 0; attempt < LEASE_ATTEMPTS; attempt++) {
            HttpResult current = request(
                    "GET", "/" + leaseIndex() + "/_doc/" + ORDINARY_LEASE_NAME, Map.of("realtime", "true"), null);
            if (current.status() == 404) {
                LeaseDocument candidate = new LeaseDocument(owner, now, now.plus(leaseDuration), 1);
                HttpResult created = writeLease(candidate, null, null);
                if (created.status() == 409) {
                    continue;
                }
                requireStatus(created, "create ordinary retention lease", 201);
                requireAcknowledged(created.body(), "create ordinary retention lease");
                return Optional.of(new Lease(owner, 1));
            }
            requireStatus(current, "read ordinary retention lease", 200);
            JsonNode source = current.body().get("_source");
            LeaseDocument existing = leaseDocument(source);
            if (existing.owner().equals(owner) || !existing.expiresAt().isAfter(now)) {
                LeaseDocument candidate =
                        new LeaseDocument(owner, now, now.plus(leaseDuration), existing.fencingToken() + 1);
                HttpResult updated = writeLease(
                        candidate,
                        current.body().get("_seq_no").longValue(),
                        current.body().get("_primary_term").longValue());
                if (updated.status() == 409) {
                    continue;
                }
                requireStatus(updated, "update ordinary retention lease", 200);
                requireAcknowledged(updated.body(), "update ordinary retention lease");
                return Optional.of(new Lease(owner, candidate.fencingToken()));
            }
            return Optional.empty();
        }
        throw new IllegalStateException("Cannot acquire ordinary retention lease after CAS conflicts");
    }

    /**
     * Realtime-проверка fencing перед одним destructive delete. Даже совпадение owner недостаточно: token должен
     * быть тем, который получил текущий цикл, а expiry должен ещё находиться в будущем.
     *
     * @param lease lease, возвращённый acquireLease текущего цикла
     * @param now текущее UTC-время
     * @throws IllegalStateException если документ отсутствует, принадлежит другому owner, token изменился или expired
     */
    public void validateLease(Lease lease, Instant now) {
        HttpResult current =
                request("GET", "/" + leaseIndex() + "/_doc/" + ORDINARY_LEASE_NAME, Map.of("realtime", "true"), null);
        if (current.status() == 404) {
            throw new IllegalStateException("Ordinary retention lease lost: document is absent");
        }
        requireStatus(current, "validate ordinary retention lease", 200);
        LeaseDocument actual = leaseDocument(current.body().get("_source"));
        if (!actual.owner().equals(lease.owner())
                || actual.fencingToken() != lease.fencingToken()
                || !actual.expiresAt().isAfter(now)) {
            throw new IllegalStateException("Ordinary retention lease lost: owner, token or expiry changed");
        }
    }

    private HttpResult writeLease(LeaseDocument document, Long seqNo, Long primaryTerm) {
        ObjectNode source = JSON.createObjectNode();
        source.put("schema_version", 1);
        source.put("name", ORDINARY_LEASE_NAME);
        source.put("owner", document.owner());
        source.put("acquired_at", document.acquiredAt().toString());
        source.put("expires_at", document.expiresAt().toString());
        source.put("fencing_token", document.fencingToken());
        source.put("content_hash", contentHash(source));
        Map<String, String> query = new HashMap<>();
        query.put("refresh", "true");
        query.put("wait_for_active_shards", "1");
        if (seqNo == null) {
            query.put("op_type", "create");
        } else {
            query.put("if_seq_no", seqNo.toString());
            query.put("if_primary_term", primaryTerm.toString());
        }
        return request("PUT", "/" + leaseIndex() + "/_doc/" + ORDINARY_LEASE_NAME, query, source.toString());
    }

    private static LeaseDocument leaseDocument(JsonNode source) {
        if (source == null
                || source.get("owner") == null
                || source.get("acquired_at") == null
                || source.get("expires_at") == null
                || source.get("fencing_token") == null) {
            throw new IllegalStateException("Ordinary retention lease document is incomplete");
        }
        return new LeaseDocument(
                source.get("owner").stringValue(),
                Instant.parse(source.get("acquired_at").stringValue()),
                Instant.parse(source.get("expires_at").stringValue()),
                source.get("fencing_token").longValue());
    }

    private static String contentHash(ObjectNode source) {
        ObjectNode canonical = source.deepCopy();
        canonical.remove("content_hash");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Every Java runtime provides SHA-256", exception);
        }
    }

    private String bucketFamily(Bucket bucket) {
        for (String family : List.of("span", "attribute", "resource")) {
            if (bucket.name().startsWith(indexPrefix(family))) {
                return family;
            }
        }
        throw new IllegalArgumentException("Bucket does not belong to an ordinary family");
    }

    private String indexPrefix(String family) {
        if (!List.of("span", "attribute", "resource").contains(family)) {
            throw new IllegalArgumentException("Only ordinary span/attribute/resource families are supported");
        }
        return prefix + "-" + family + "-v1-";
    }

    private String leaseIndex() {
        return prefix + "-lease-v1";
    }

    private static void aliasAction(ArrayNode actions, String operation, String index, String alias) {
        actions.addObject().putObject(operation).put("index", index).put("alias", alias);
    }

    private static void requireStatus(HttpResult response, String operation, int... allowed) {
        for (int status : allowed) {
            if (response.status() == status) {
                return;
            }
        }
        throw new IllegalStateException(
                "OpenSearch ordinary retention request failed: " + operation + ", status=" + response.status());
    }

    private static void requireAcknowledged(JsonNode body, String operation) {
        JsonNode acknowledged = body.get("acknowledged");
        if (acknowledged != null && !acknowledged.booleanValue()) {
            throw new IllegalStateException("OpenSearch ordinary retention request was not acknowledged: " + operation);
        }
    }

    private HttpResult request(String method, String endpoint, Map<String, String> query, String body) {
        try {
            Requests.JsonBodyBuilder builder =
                    Requests.builder().method(method).endpoint(endpoint).query(query);
            if (body != null) {
                builder.json(body);
            }
            try (Response response = client.generic().execute(builder.build())) {
                JsonNode responseBody = response.getBody()
                        .map(value -> {
                            String content = value.bodyAsString();
                            return content.isBlank() ? NullNode.getInstance() : JSON.readTree(content);
                        })
                        .orElseGet(NullNode::getInstance);
                return new HttpResult(response.getStatus(), responseBody);
            }
        } catch (IOException exception) {
            throw new UncheckedIOException("OpenSearch ordinary retention request failed: " + method, exception);
        }
    }

    /** Проверенный HTTP status и тело административного ответа. */
    private record HttpResult(int status, JsonNode body) {}

    /** Данные lease до вычисления обязательного content_hash. */
    private record LeaseDocument(String owner, Instant acquiredAt, Instant expiresAt, long fencingToken) {}

    /**
     * Доказательство владения destructive maintenance. Seq/primary term нужны только для CAS приобретения и потому
     * не переносятся между отдельными validate вызовами; realtime source остаётся источником актуального token.
     *
     * @param owner владелец текущего ingester instance
     * @param fencingToken монотонный token, выданный CAS
     */
    public record Lease(String owner, long fencingToken) {}
}
