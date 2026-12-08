package ru.aasmc.tracing.collector.opensearch.schema;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.generic.Requests;
import org.opensearch.client.opensearch.generic.Response;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.NullNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Идемпотентно создаёт versioned index templates, permanent indices, ordinary time buckets и read aliases.
 * Существующий ресурс используется повторно только после semantic compatibility check; конфликтующий template,
 * mapping, setting или concrete bucket name останавливает работу вместо скрытого изменения пользовательских данных.
 * Новая версия схемы создаёт новые ресурсы и не переписывает уже созданные indices прежней версии.
 *
 * <p>JSON templates не содержат комментариев, поэтому их общий контракт зафиксирован здесь: включённый _source,
 * strict root mapping, dynamic:false для произвольного OTLP JSON, date_nanos для времени, keyword для ID,
 * schema_version и content_hash, точные числовые типы и nested members/correlations. Important registry дополнительно
 * содержит DELETING state, deleting_since и long deletion_fencing_token для CAS cleanup и отказа прежнему владельцу.
 * Все indices получают один primary shard, ноль replicas, request translog durability, короткий refresh interval и
 * best_compression. При
 * создании concrete index ожидается один active shard, а автоматическое создание indices отклоняется.
 *
 * <p>Временные buckets нужны для последующего удаления истёкших данных целыми indices; они не определяют sharding
 * внутри index. Phase 1 создаёт только current/next buckets, чтобы запись продолжалась на ближайшей границе
 * интервала. Существующие buckets сохраняются в read alias, а создание более далёких buckets и retention cleanup
 * выполняются maintenance в Phase 2.
 */
public final class OpenSearchSchemaProvisioner {

    private static final Pattern PREFIX = Pattern.compile("[a-z][a-z0-9-]*");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> ORDINARY = List.of("span", "attribute", "resource");
    private static final List<String> PERMANENT = List.of(
            "important-span",
            "important-attribute",
            "important-resource",
            "important-registry",
            "settings",
            "operation",
            "operation-work",
            "operation-checkpoint",
            "lease");

    private final OpenSearchClient client;
    private final String prefix;
    private final Clock clock;
    private final Duration bucketDuration;
    private final String searchRefreshInterval;
    private final Map<String, JsonNode> templates;

    /**
     * Загружает templates и фиксирует ownership создаваемых ресурсов. Часы делают выбор current/next buckets
     * детерминированным и позволяют повторять provisioning с одинаковым результатом на одной временной границе.
     *
     * @param client client для административных вызовов; его жизненный цикл принадлежит вызывающему приложению
     * @param prefix lowercase префикс семейства ресурсов, например {@code tc} или изолированный тестовый префикс
     * @param clock источник времени для выбора текущего bucket; используется шкала UTC
     * @throws NullPointerException если client или clock равен {@code null}
     * @throws IllegalArgumentException если prefix содержит недопустимые символы
     * @throws IllegalStateException если отсутствует обязательный template resource
     * @throws UncheckedIOException если template resource невозможно прочитать
     */
    public OpenSearchSchemaProvisioner(OpenSearchClient client, String prefix, Clock clock) {
        this(client, prefix, clock, IndexNames.BUCKET_DURATION);
    }

    /** Создаёт provisioner с явной UTC bucket-сеткой ordinary indices. */
    public OpenSearchSchemaProvisioner(OpenSearchClient client, String prefix, Clock clock, Duration bucketDuration) {
        this(client, prefix, clock, bucketDuration, Duration.ofSeconds(1));
    }

    /** Позволяет demo выбрать более короткий search refresh, сохраняя одну секунду по умолчанию. */
    public OpenSearchSchemaProvisioner(
            OpenSearchClient client,
            String prefix,
            Clock clock,
            Duration bucketDuration,
            Duration searchRefreshInterval) {
        this.client = Objects.requireNonNull(client, "client");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.bucketDuration = Objects.requireNonNull(bucketDuration, "bucketDuration");
        Objects.requireNonNull(searchRefreshInterval, "searchRefreshInterval");
        if (searchRefreshInterval.isNegative()
                || searchRefreshInterval.isZero()
                || searchRefreshInterval.toMillis() < 1) {
            throw new IllegalArgumentException("OpenSearch search refresh interval must be at least 1 ms");
        }
        this.searchRefreshInterval = searchRefreshInterval.toMillis() % 1_000 == 0
                ? searchRefreshInterval.toSeconds() + "s"
                : searchRefreshInterval.toMillis() + "ms";
        if (prefix == null || !PREFIX.matcher(prefix).matches()) {
            throw new IllegalArgumentException("Invalid OpenSearch resource prefix: " + prefix);
        }
        IndexNames.bucket(prefix + "-span-v1-", Instant.EPOCH, bucketDuration);
        this.prefix = prefix;
        this.templates = loadTemplates();
    }

    /**
     * Выполняет полный идемпотентный цикл инициализации. Сначала запрещается auto-create и проверяются templates,
     * затем permanent indices, после чего создаются current/next ordinary buckets и синхронизируются aliases.
     * Существующие ordinary buckets включаются в ожидаемый alias, поэтому повторный вызов не сокращает область
     * чтения и не удаляет данные. Порядок списков стабилен, чтобы одинаковое состояние давало одинаковые действия.
     *
     * @throws IllegalStateException если ресурс несовместим, обязательный template отсутствует либо API вернул
     *                               неожиданный статус
     * @throws IllegalArgumentException если существующий ordinary index имеет неканоническое bucket name
     * @throws UncheckedIOException если вызов OpenSearch или чтение ответа завершился ошибкой ввода-вывода
     */
    public void provision() {
        request(
                "PUT",
                "/_cluster/settings",
                Map.of(),
                "{\"persistent\":{\"action.auto_create_index\":\"false\"}}",
                200);
        templates.keySet().forEach(this::ensureTemplate);
        PERMANENT.forEach(name -> ensureIndex(prefix + "-" + name + "-v1", name));
        Instant now = clock.instant();
        for (String family : ORDINARY) {
            String indexPrefix = prefix + "-" + family + "-v1-";
            Set<String> indices = discoverOrdinaryIndices(family, indexPrefix);
            for (Instant instant : List.of(now, now.plus(bucketDuration))) {
                String bucket =
                        IndexNames.bucket(indexPrefix, instant, bucketDuration).name();
                ensureIndex(bucket, family);
                indices.add(bucket);
            }
            reconcileReadAlias(family, indices);
        }
    }

    /**
     * Создаёт отсутствующий template, а существующий только сравнивает с эталоном. PUT не выполняется для
     * существующего имени, поэтому конфликтная пользовательская версия не может быть перезаписана provisioning.
     *
     * @param name короткое имя семейства без prefix и версии
     * @throws IllegalStateException если существующий template семантически отличается или API вернул ошибку
     * @throws UncheckedIOException если проверка или создание завершилась ошибкой ввода-вывода
     */
    private void ensureTemplate(String name) {
        String templateName = prefix + "-" + name + "-v1";
        HttpResult existing = request("GET", "/_index_template/" + templateName, Map.of(), null, 200, 404);
        if (existing.status() == 200) {
            JsonNode actual = existing.body().get("index_templates").get(0).get("index_template");
            if (!compatibleTemplate(templates.get(name), actual)) {
                throw new IllegalStateException("Incompatible index template: " + templateName + "; expected="
                        + templates.get(name) + ", actual=" + actual);
            }
            return;
        }
        request(
                "PUT",
                "/_index_template/" + templateName,
                Map.of(),
                templates.get(name).toString(),
                200);
    }

    /**
     * Нормализует только документированную серверную форму template. OpenSearch переносит settings под index,
     * возвращает числовые значения строками, раскрывает translog.durability в объект и добавляет пустой composed_of.
     * Эти представления считаются эквивалентными исходному JSON; любое другое значение, дополнительная настройка
     * или отличие mapping остаются конфликтом. Нормализация выполняется на копиях и не меняет эталонные templates.
     *
     * @param expected эталонный template из classpath
     * @param actual template, возвращённый OpenSearch
     * @return {@code true} только при семантическом совпадении после допустимой нормализации
     */
    private static boolean compatibleTemplate(JsonNode expected, JsonNode actual) {
        ObjectNode canonical = (ObjectNode) expected.deepCopy();
        ObjectNode template = (ObjectNode) canonical.get("template");
        ObjectNode sourceSettings = (ObjectNode) template.get("settings");
        ObjectNode indexSettings = JSON.createObjectNode();
        sourceSettings.properties().forEach(entry -> {
            if (entry.getKey().equals("translog.durability")) {
                indexSettings
                        .putObject("translog")
                        .put("durability", entry.getValue().stringValue());
            } else {
                indexSettings.put(
                        entry.getKey(),
                        entry.getValue().isString()
                                ? entry.getValue().stringValue()
                                : entry.getValue().toString());
            }
        });
        template.set("settings", JSON.createObjectNode().set("index", indexSettings));
        ObjectNode normalizedActual = (ObjectNode) actual.deepCopy();
        if (expected.get("composed_of") == null
                && normalizedActual.get("composed_of") != null
                && normalizedActual.get("composed_of").isEmpty()) {
            normalizedActual.remove("composed_of");
        }
        return canonical.equals(normalizedActual);
    }

    /**
     * Создаёт отсутствующий concrete index через применяемый к нему template и ожидает один active shard. Для
     * нового и существующего index затем независимо проверяются mapping и MVP-settings; никакие PUT mapping/settings
     * для существующего index не выполняются. Так повторный запуск восстанавливает отсутствующий bucket, но не
     * исправляет конфликт молчаливой мутацией.
     *
     * @param index полное имя permanent index или canonical ordinary bucket
     * @param templateName короткое имя template, задающее ожидаемый mapping
     * @throws IllegalStateException если mapping или обязательная настройка отличается либо API вернул ошибку
     * @throws UncheckedIOException если создание или проверка завершилась ошибкой ввода-вывода
     */
    private void ensureIndex(String index, String templateName) {
        HttpResult existing = request("HEAD", "/" + index, Map.of(), null, 200, 404);
        if (existing.status() == 404) {
            request("PUT", "/" + index, Map.of("wait_for_active_shards", "1"), "{}", 200);
        }
        JsonNode actualMapping = request("GET", "/" + index + "/_mapping", Map.of(), null, 200)
                .body()
                .get(index)
                .get("mappings");
        JsonNode expectedMapping = templates.get(templateName).get("template").get("mappings");
        if (!compatibleMapping(expectedMapping, actualMapping)) {
            throw new IllegalStateException("Incompatible index mapping: " + index + "; expected=" + expectedMapping
                    + ", actual=" + actualMapping);
        }
        JsonNode settings = request("GET", "/" + index + "/_settings", Map.of(), null, 200)
                .body()
                .get(index)
                .get("settings")
                .get("index");
        validateSetting(index, "number_of_shards", settings.get("number_of_shards"), "1");
        validateSetting(index, "number_of_replicas", settings.get("number_of_replicas"), "0");
        validateSetting(index, "refresh_interval", settings.get("refresh_interval"), searchRefreshInterval);
        validateSetting(index, "codec", settings.get("codec"), "best_compression");
        validateSetting(index, "translog.durability", settings.path("translog").get("durability"), "request");
    }

    /**
     * Учитывает, что GET mapping опускает _source.enabled=true как значение по умолчанию. Только это отсутствие
     * нормализуется: явный _source.enabled=false сравнивается с эталоном и отклоняется, а dynamic, routing и все
     * properties должны совпадать без подмены или добавления полей.
     *
     * @param expected mapping из эталонного template
     * @param actual mapping существующего index
     * @return {@code true} при совпадении mapping с учётом только допустимого default _source
     */
    private static boolean compatibleMapping(JsonNode expected, JsonNode actual) {
        ObjectNode expectedMapping = (ObjectNode) expected.deepCopy();
        expectedMapping.remove("_source");
        ObjectNode actualMapping = (ObjectNode) actual.deepCopy();
        JsonNode actualSource = actualMapping.remove("_source");
        return expectedMapping.equals(actualMapping)
                && (actualSource == null || expected.get("_source").equals(actualSource));
    }

    /**
     * Сравнивает скалярную настройку после серверного преобразования чисел в строки. Отсутствующее значение также
     * становится ошибкой, а не трактуется как допустимый default.
     *
     * @param index имя проверяемого index для диагностики
     * @param name каноническое имя настройки для диагностики
     * @param actual значение из GET settings или {@code null}, если сервер его не вернул
     * @param expected обязательное строковое представление значения
     * @throws IllegalStateException если фактическое значение отсутствует или отличается от ожидаемого
     */
    private static void validateSetting(String index, String name, JsonNode actual, String expected) {
        String value = actual != null && actual.isString() ? actual.stringValue() : String.valueOf(actual);
        if (!expected.equals(value)) {
            throw new IllegalStateException("Incompatible index setting '" + name + "' for " + index + ": expected="
                    + expected + ", actual=" + value);
        }
    }

    /**
     * Находит существующие concrete indices одного ordinary семейства и валидирует каждое имя через IndexNames.
     * Неканонический индекс внутри versioned namespace является ошибкой: включать его в alias нельзя, а удалять или
     * переименовывать чужие данные provisioning не вправе.
     *
     * @param family имя ordinary семейства для контекста вызова
     * @param indexPrefix версионированный префикс, включая завершающий дефис перед UTC-суффиксом
     * @return отсортированный набор существующих canonical bucket names; старые buckets сохраняются для alias
     * @throws IllegalArgumentException если найдено неканоническое bucket name
     * @throws UncheckedIOException если чтение каталога indices завершилось ошибкой
     */
    private Set<String> discoverOrdinaryIndices(String family, String indexPrefix) {
        JsonNode response = request(
                        "GET", "/_cat/indices/" + indexPrefix + "*", Map.of("format", "json", "h", "index"), null, 200)
                .body();
        Set<String> indices = new TreeSet<>();
        for (JsonNode item : response) {
            String index = item.get("index").stringValue();
            IndexNames.parseBucket(indexPrefix, index, bucketDuration);
            indices.add(index);
        }
        return indices;
    }

    /**
     * Вычисляет разницу между фактическим и ожидаемым составом read alias и отправляет все add/remove одним
     * атомарным запросом _aliases. Пустая разница не вызывает API. Ожидаемый набор содержит и старые buckets, поэтому
     * provisioning не сокращает чтение; удаляются только посторонние indices из alias, сами indices не удаляются.
     *
     * @param family ordinary семейство, определяющее имя read alias
     * @param expectedIndices canonical buckets, которые должны читаться через alias, отсортированные для повторяемости
     * @throws IllegalStateException если OpenSearch отклонил атомарное обновление
     * @throws UncheckedIOException если чтение или обновление alias завершилось ошибкой ввода-вывода
     */
    private void reconcileReadAlias(String family, Set<String> expectedIndices) {
        String alias = prefix + "-" + family + "-read-v1";
        HttpResult response = request("GET", "/_alias/" + alias, Map.of(), null, 200, 404);
        Set<String> currentIndices = new TreeSet<>();
        if (response.status() == 200) {
            response.body().properties().forEach(entry -> currentIndices.add(entry.getKey()));
        }
        Set<String> removals = new TreeSet<>(currentIndices);
        removals.removeAll(expectedIndices);
        Set<String> additions = new TreeSet<>(expectedIndices);
        additions.removeAll(currentIndices);
        if (removals.isEmpty() && additions.isEmpty()) {
            return;
        }
        ObjectNode request = JSON.createObjectNode();
        ArrayNode actions = request.putArray("actions");
        removals.forEach(index -> aliasAction(actions, "remove", index, alias));
        additions.forEach(index -> aliasAction(actions, "add", index, alias));
        request("POST", "/_aliases", Map.of(), request.toString(), 200);
    }

    private static void aliasAction(ArrayNode actions, String operation, String index, String alias) {
        ObjectNode action = actions.addObject();
        action.putObject(operation).put("index", index).put("alias", alias);
    }

    /**
     * Читает неизменяемые JSON templates из classpath и подставляет только безопасный resource prefix. Порядок
     * обычных и permanent семейств сохраняется для детерминированного provisioning. Отсутствие resource является
     * ошибкой сборки/упаковки, а не поводом продолжить с частичной схемой.
     *
     * @return неизменяемая map: короткое имя семейства -> эталонный template
     * @throws IllegalStateException если обязательный resource отсутствует
     * @throws UncheckedIOException если resource или JSON не удалось прочитать
     */
    private Map<String, JsonNode> loadTemplates() {
        Map<String, JsonNode> loaded = new LinkedHashMap<>();
        List<String> names = new ArrayList<>(ORDINARY);
        names.addAll(PERMANENT);
        for (String name : names) {
            String resource = "/opensearch/templates/" + name + "-v1.json";
            try (InputStream input = OpenSearchSchemaProvisioner.class.getResourceAsStream(resource)) {
                if (input == null) {
                    throw new IllegalStateException("Missing OpenSearch template resource: " + resource);
                }
                String source = new String(input.readAllBytes(), StandardCharsets.UTF_8).replace("__PREFIX__", prefix);
                ObjectNode template = (ObjectNode) JSON.readTree(source);
                ((ObjectNode) template.get("template").get("settings")).put("refresh_interval", searchRefreshInterval);
                loaded.put(name, template);
            } catch (IOException exception) {
                throw new UncheckedIOException("Cannot read OpenSearch template: " + resource, exception);
            }
        }
        return Collections.unmodifiableMap(loaded);
    }

    /**
     * Выполняет административный вызов и явно проверяет HTTP status: generic API не считает каждый неуспешный статус
     * исключением. Response закрывается на всех путях, тело при наличии разбирается в JSON, пустое тело представлено
     * NullNode. Payload не логируется; в ошибку включаются только method, endpoint, status и reason.
     *
     * @param method HTTP-метод административного вызова
     * @param endpoint конкретный endpoint без пользовательских документов
     * @param query query-параметры, например wait_for_active_shards или формат каталога
     * @param body JSON-тело либо {@code null} для HEAD/GET без тела
     * @param expectedStatuses допустимые статусы, включая 404 там, где отсутствие ресурса является сценарием
     * @return проверенный HTTP status и разобранное либо пустое тело
     * @throws IllegalStateException если сервер вернул статус вне списка
     * @throws UncheckedIOException если вызов или чтение response завершилось ошибкой ввода-вывода
     */
    private HttpResult request(
            String method, String endpoint, Map<String, String> query, String body, int... expectedStatuses) {
        try {
            Requests.JsonBodyBuilder builder =
                    Requests.builder().method(method).endpoint(endpoint).query(query);
            if (body != null) {
                builder.json(body);
            }
            try (Response response = client.generic().execute(builder.build())) {
                boolean expected = false;
                for (int status : expectedStatuses) {
                    expected |= response.getStatus() == status;
                }
                if (!expected) {
                    throw new IllegalStateException("OpenSearch schema request failed: " + method + " " + endpoint
                            + " -> " + response.getStatus() + " " + response.getReason());
                }
                JsonNode responseBody = response.getBody()
                        .map(value -> {
                            String content = value.bodyAsString();
                            return content.isBlank() ? NullNode.getInstance() : JSON.readTree(content);
                        })
                        .orElseGet(NullNode::getInstance);
                return new HttpResult(response.getStatus(), responseBody);
            }
        } catch (IOException exception) {
            throw new UncheckedIOException("OpenSearch schema request failed: " + method + " " + endpoint, exception);
        }
    }

    /**
     * Неизменяемый ответ административного вызова.
     *
     * @param status HTTP status после проверки допустимости
     * @param body JSON-тело или NullNode, если ответ пуст
     */
    private record HttpResult(int status, JsonNode body) {}
}
