package ru.aasmc.tracing.collector.opensearch.write;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.generic.Requests;
import org.opensearch.client.opensearch.generic.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.NullNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Выполняет ограниченные по actions/bytes NDJSON Bulk-запросы и доказывает результат каждой create-операции.
 * Повторяемый пакет не перезаписывает документы: 409 принимается после realtime GET с тем же routing и
 * совпадающим content_hash; ordinary resource допускает и другой seen_at, потому что его natural ID — hash содержимого.
 * Любой item error, shard failure, неполный ответ или HTTP error отклоняет sub-bulk;
 * transport/429/503/timeout повторяются ограниченное число раз с exponential backoff и jitter.
 *
 * <p>Executor не создаёт indices и не включает refresh. Concrete buckets обеспечивает maintenance, а успешная
 * запись становится searchable по обычному refresh interval. Частично принятый sub-bulk восстанавливается повтором
 * тех же deterministic create-операций, а не транзакцией или rollback.
 */
public final class OpenSearchBulkExecutor {

    private static final Logger LOG = LoggerFactory.getLogger(OpenSearchBulkExecutor.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final OpenSearchClient client;
    private final MeterRegistry registry;
    private final int maxActions;
    private final long maxBytes;
    private final int maxAttempts;
    private final Duration initialBackoff;
    private final Duration maxBackoff;
    private final DistributionSummary requestActions;
    private final DistributionSummary requestBytes;

    /**
     * Настраивает физические пределы и bounded retry. Один документ больше maxBytes отправляется отдельным запросом:
     * иначе корректный большой документ невозможно было бы записать, а разбиение зациклилось бы.
     *
     * @param client явно сконфигурированный client; executor не владеет его жизненным циклом
     * @param registry registry для метрик только с counts, bytes и категориями ошибок
     * @param maxActions положительный предел create-операций в одном HTTP Bulk
     * @param maxBytes положительный предел UTF-8 байтов NDJSON action и source строк
     * @param maxAttempts общее положительное число попыток одного sub-bulk, включая первую
     * @param initialBackoff положительная начальная пауза перед повтором
     * @param maxBackoff верхняя граница exponential backoff, не меньше начальной паузы
     */
    public OpenSearchBulkExecutor(
            OpenSearchClient client,
            MeterRegistry registry,
            int maxActions,
            long maxBytes,
            int maxAttempts,
            Duration initialBackoff,
            Duration maxBackoff) {
        this.client = Objects.requireNonNull(client, "client");
        this.registry = Objects.requireNonNull(registry, "registry");
        if (maxActions <= 0 || maxBytes <= 0 || maxAttempts <= 0) {
            throw new IllegalArgumentException("Bulk action, byte and attempt limits must be positive");
        }
        if (initialBackoff.isNegative()
                || initialBackoff.isZero()
                || maxBackoff.isNegative()
                || maxBackoff.isZero()
                || maxBackoff.compareTo(initialBackoff) < 0) {
            throw new IllegalArgumentException("Bulk backoff durations must be positive and ordered");
        }
        this.maxActions = maxActions;
        this.maxBytes = maxBytes;
        this.maxAttempts = maxAttempts;
        this.initialBackoff = initialBackoff;
        this.maxBackoff = maxBackoff;
        this.requestActions = DistributionSummary.builder("tcs.opensearch.bulk.actions")
                .baseUnit("actions")
                .register(registry);
        this.requestBytes = DistributionSummary.builder("tcs.opensearch.bulk.bytes")
                .baseUnit("bytes")
                .register(registry);
    }

    /**
     * Записывает операции в переданном порядке. Разбиение не меняет resource/span/attribute последовательность,
     * выбранную writer, и каждый следующий sub-bulk начинается только после полного успеха предыдущего. При ошибке
     * уже принятые документы остаются в OpenSearch и будут распознаны как дубли при повторе Kafka пакета.
     *
     * @param operations create-операции одного ordinary family и concrete bucket; пустой список допустим
     * @throws BulkFailure если полный успех всех операций не доказан
     */
    public void execute(List<CreateOperation> operations) {
        for (List<CreateOperation> split : split(operations)) {
            try {
                executeWithRetry(split);
            } catch (BulkFailure failure) {
                counter("failures", failure.category().name().toLowerCase()).increment();
                throw failure;
            }
        }
    }

    private List<List<CreateOperation>> split(List<CreateOperation> operations) {
        List<List<CreateOperation>> result = new ArrayList<>();
        List<CreateOperation> current = new ArrayList<>();
        long currentBytes = 0;
        for (CreateOperation operation : operations) {
            long operationBytes = operation.serializedBytes();
            if (!current.isEmpty() && (current.size() == maxActions || currentBytes + operationBytes > maxBytes)) {
                result.add(List.copyOf(current));
                current.clear();
                currentBytes = 0;
            }
            current.add(operation);
            currentBytes += operationBytes;
        }
        if (!current.isEmpty()) {
            result.add(List.copyOf(current));
        }
        return result;
    }

    private void executeWithRetry(List<CreateOperation> operations) {
        String ndjson = ndjson(operations);
        requestActions.record(operations.size());
        requestBytes.record(ndjson.getBytes(StandardCharsets.UTF_8).length);
        for (int attempt = 1; ; attempt++) {
            try {
                executeOnce(operations, ndjson);
                counter("requests", "success").increment();
                return;
            } catch (BulkFailure failure) {
                if (!failure.retriable() || attempt == maxAttempts) {
                    if (failure.retriable()) {
                        throw new BulkFailure(
                                BulkFailure.Category.RETRY_EXHAUSTED,
                                false,
                                "OpenSearch bulk retry exhausted: category=" + failure.category(),
                                failure);
                    }
                    throw failure;
                }
                counter("retries", failure.category().name().toLowerCase()).increment();
                LOG.warn(
                        "OpenSearch bulk retry scheduled: actions={}, attempt={}, category={}",
                        operations.size(),
                        attempt,
                        failure.category());
                sleep(backoff(attempt));
            }
        }
    }

    private void executeOnce(List<CreateOperation> operations, String ndjson) {
        HttpResult response = request("POST", "/_bulk", Map.of("wait_for_active_shards", "1"), ndjson);
        if (response.status() != 200) {
            throw httpFailure("bulk", response);
        }
        JsonNode errors = response.body().get("errors");
        JsonNode items = response.body().get("items");
        if (errors == null || !errors.isBoolean() || items == null || !items.isArray()) {
            throw invalidResponse("Bulk response has no errors/items contract");
        }
        if (items.size() != operations.size()) {
            throw invalidResponse("Bulk response item count differs from request count");
        }
        int duplicateItems = 0;
        for (int index = 0; index < operations.size(); index++) {
            JsonNode create = items.get(index).get("create");
            if (create != null && create.path("status").intValue() == 409) {
                duplicateItems++;
            }
            inspectItem(operations.get(index), items.get(index));
        }
        if (errors.booleanValue() != (duplicateItems > 0)) {
            throw invalidResponse("Bulk errors flag does not match the accepted duplicate items");
        }
    }

    private void inspectItem(CreateOperation operation, JsonNode item) {
        JsonNode create = item == null ? null : item.get("create");
        JsonNode statusNode = create == null ? null : create.get("status");
        if (create == null || statusNode == null || !statusNode.canConvertToInt()) {
            throw invalidResponse("Bulk item has no create/status result");
        }
        int status = statusNode.intValue();
        if (status == 409) {
            acceptDuplicate(operation);
            return;
        }
        if (status != 201) {
            throw itemFailure(create, status);
        }
        if (create.get("error") != null && !create.get("error").isNull()) {
            throw new BulkFailure(
                    BulkFailure.Category.INVALID_RESPONSE, false, "Successful bulk item contains an error");
        }
        inspectShards(create.get("_shards"));
    }

    private void inspectShards(JsonNode shards) {
        if (shards == null
                || shards.get("total") == null
                || shards.get("successful") == null
                || shards.get("failed") == null) {
            throw invalidResponse("Bulk item has no shard result");
        }
        int total = shards.get("total").intValue();
        int successful = shards.get("successful").intValue();
        int failed = shards.get("failed").intValue();
        JsonNode failures = shards.get("failures");
        if (total <= 0
                || successful != total
                || failed != 0
                || (failures != null && failures.isArray() && !failures.isEmpty())) {
            throw new BulkFailure(
                    BulkFailure.Category.RETRY_EXHAUSTED,
                    true,
                    "Bulk item shard result is incomplete: total=" + total + ", successful=" + successful + ", failed="
                            + failed);
        }
    }

    private void acceptDuplicate(CreateOperation operation) {
        HttpResult existing = request(
                "GET",
                "/" + operation.index() + "/_doc/" + operation.id(),
                Map.of("routing", operation.routing(), "realtime", "true"),
                null);
        if (existing.status() == 404) {
            String errorType = errorType(existing.body());
            if (errorType.equals("index_not_found_exception")) {
                throw expiredBucket();
            }
            throw new BulkFailure(
                    BulkFailure.Category.RETRY_EXHAUSTED,
                    true,
                    "Conflicting document is not yet visible to realtime GET");
        }
        if (existing.status() != 200) {
            throw httpFailure("realtime GET", existing);
        }
        JsonNode found = existing.body().get("found");
        JsonNode hash = existing.body().path("_source").get("content_hash");
        if (found == null || !found.booleanValue() || hash == null || !hash.isString()) {
            throw invalidResponse("Realtime GET did not prove the conflicting document content");
        }
        if (!operation.acceptExistingWithDifferentContent()
                && !operation.document().get("content_hash").stringValue().equals(hash.stringValue())) {
            throw new BulkFailure(
                    BulkFailure.Category.CONFLICT, false, "Natural ID conflict with a different content hash");
        }
    }

    private BulkFailure itemFailure(JsonNode create, int status) {
        String type = errorType(create.get("error"));
        if (type.equals("index_not_found_exception") || status == 404) {
            return expiredBucket();
        }
        if (retriableStatus(status)) {
            return new BulkFailure(
                    BulkFailure.Category.RETRY_EXHAUSTED,
                    true,
                    "Retriable bulk item failure: status=" + status + ", type=" + type);
        }
        return new BulkFailure(
                BulkFailure.Category.NON_RETRIABLE,
                false,
                "Non-retriable bulk item failure: status=" + status + ", type=" + type);
    }

    private BulkFailure httpFailure(String operation, HttpResult response) {
        String type = errorType(response.body().get("error"));
        if (type.equals("index_not_found_exception") || response.status() == 404) {
            return expiredBucket();
        }
        if (retriableStatus(response.status())) {
            return new BulkFailure(
                    BulkFailure.Category.RETRY_EXHAUSTED,
                    true,
                    "Retriable OpenSearch " + operation + " response: status=" + response.status() + ", type=" + type);
        }
        return new BulkFailure(
                BulkFailure.Category.NON_RETRIABLE,
                false,
                "Non-retriable OpenSearch " + operation + " response: status=" + response.status() + ", type=" + type);
    }

    private static boolean retriableStatus(int status) {
        return status == 408
                || status == 425
                || status == 429
                || status == 500
                || status == 502
                || status == 503
                || status == 504;
    }

    private static BulkFailure expiredBucket() {
        return new BulkFailure(BulkFailure.Category.EXPIRED_BUCKET, false, "Concrete OpenSearch bucket does not exist");
    }

    private static BulkFailure invalidResponse(String message) {
        return new BulkFailure(BulkFailure.Category.INVALID_RESPONSE, false, message);
    }

    private static String errorType(JsonNode error) {
        JsonNode type = error == null ? null : error.get("type");
        return type != null && type.isString() ? type.stringValue() : "unknown";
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
        } catch (IOException | RuntimeException exception) {
            if (exception instanceof BulkFailure failure) {
                throw failure;
            }
            throw new BulkFailure(
                    BulkFailure.Category.RETRY_EXHAUSTED,
                    true,
                    "OpenSearch transport failure: operation=" + method,
                    exception);
        }
    }

    private Duration backoff(int attempt) {
        long initial = initialBackoff.toMillis();
        long maximum = maxBackoff.toMillis();
        long exponential = initial;
        for (int step = 1; step < attempt && exponential < maximum; step++) {
            exponential = Math.min(maximum, exponential * 2);
        }
        long lower = exponential / 2;
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(lower, exponential + 1));
    }

    private void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new BulkFailure(
                    BulkFailure.Category.RETRY_EXHAUSTED, false, "OpenSearch bulk retry interrupted", exception);
        }
    }

    private Counter counter(String name, String outcome) {
        return registry.counter("tcs.opensearch.bulk." + name, "outcome", outcome);
    }

    private static String ndjson(List<CreateOperation> operations) {
        StringBuilder body = new StringBuilder();
        for (CreateOperation operation : operations) {
            body.append(operation.actionJson()).append('\n');
            body.append(operation.document()).append('\n');
        }
        return body.toString();
    }

    /** Проверенный HTTP response без непрочитанного тела. */
    private record HttpResult(int status, JsonNode body) {}

    /**
     * Одна deterministic create-операция. Routing обязателен для всех ordinary mappings и повторяется при duplicate
     * GET, поэтому невозможно случайно подтвердить документ на другом shard.
     *
     * @param index существующий concrete bucket, не alias и не pattern
     * @param id natural ID из {@code DocumentIds}
     * @param routing trace ID для span/attribute или resource hash для resource
     * @param document полный JSON _source с content_hash
     * @param acceptExistingWithDifferentContent разрешает существующий ordinary resource с другим seen_at;
     *        остальные документы по-прежнему отклоняют отличающийся content hash
     */
    public record CreateOperation(
            String index, String id, String routing, ObjectNode document, boolean acceptExistingWithDifferentContent) {

        public CreateOperation(String index, String id, String routing, ObjectNode document) {
            this(index, id, routing, document, false);
        }

        /**
         * Проверяет обязательные адресные компоненты и сохраняет защитную копию документа, чтобы последующая мутация
         * mapper результата не меняла bytes/content hash между повторами.
         */
        public CreateOperation {
            Objects.requireNonNull(index, "index");
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(routing, "routing");
            Objects.requireNonNull(document, "document");
            document = document.deepCopy();
        }

        /** Возвращает action line без source; порядок metadata полей стабилен для ограничения bytes. */
        String actionJson() {
            ObjectNode action = JSON.createObjectNode();
            action.putObject("create").put("_index", index).put("_id", id).put("routing", routing);
            return action.toString();
        }

        /** Считает точный размер обеих NDJSON строк, включая переводы строк. */
        long serializedBytes() {
            return actionJson().getBytes(StandardCharsets.UTF_8).length
                    + document.toString().getBytes(StandardCharsets.UTF_8).length
                    + 2L;
        }
    }
}
