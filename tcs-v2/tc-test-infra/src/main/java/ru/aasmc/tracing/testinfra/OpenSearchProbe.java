package ru.aasmc.tracing.testinfra;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.mapping.Property;
import org.opensearch.client.opensearch.cluster.PendingTasksResponse;
import org.opensearch.client.opensearch.core.CreatePitResponse;
import org.opensearch.client.opensearch.core.GetAllPitsResponse;
import org.opensearch.client.opensearch.core.GetResponse;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.indices.GetAliasResponse;
import org.opensearch.client.transport.endpoints.BooleanResponse;
import tools.jackson.databind.JsonNode;

/**
 * Небольшой проверочный адаптер реальных API OpenSearch для интеграционных тестов. Он не логирует документы и не
 * владеет client: transport создаётся и закрывается вызывающей стороной. Destructive операция существует только в
 * reset и требует конкретный fixture owner prefix, поэтому параллельные владельцы не могут удалить ресурсы друг
 * друга. Глобальные cluster settings и resources других owners не изменяются.
 */
public class OpenSearchProbe {

    private static final Pattern FIXTURE_PREFIX = Pattern.compile("tc-test-[a-z0-9]+(?:-[a-z0-9]+)*");
    private static final List<String> TEMPLATE_NAMES = List.of(
            "span",
            "attribute",
            "resource",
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

    /**
     * Принимает уже настроенный client без передачи владения его жизненным циклом.
     *
     * @param client client, используемый для реальных запросов к тестовому узлу
     */
    public OpenSearchProbe(OpenSearchClient client) {
        this.client = client;
    }

    /**
     * Идемпотентно удаляет indices только вида {@code fixturePrefix-*} и versioned templates только того же owner.
     * Aliases исчезают вместе с их indices. Игнорирование отсутствующих indices позволяет вызывать reset до и после
     * fixture. Каждый параллельный fixture обязан иметь уникальный полный prefix; общий {@code tc-test} и wildcard
     * отклоняются. Никаких глобальных cluster settings reset не меняет.
     *
     * @param fixturePrefix конкретный owner в формате {@code tc-test-<owner>}, без wildcard и завершающего {@code -*}
     * @throws IllegalArgumentException если prefix пуст, равен общему tc-test или содержит недопустимые символы
     * @throws IOException если удаление scoped resources завершилось ошибкой ввода-вывода
     */
    public void reset(String fixturePrefix) throws IOException {
        if (fixturePrefix == null || !FIXTURE_PREFIX.matcher(fixturePrefix).matches()) {
            throw new IllegalArgumentException("OpenSearch fixture prefix must be a concrete tc-test owner");
        }
        client.indices().delete(d -> d.index(fixturePrefix + "-*").ignoreUnavailable(true));
        for (String name : TEMPLATE_NAMES) {
            String template = fixturePrefix + "-" + name + "-v1";
            if (client.indices().existsIndexTemplate(e -> e.name(template)).value()) {
                client.indices().deleteIndexTemplate(d -> d.name(template));
            }
        }
    }

    /**
     * Проверяет существование concrete index без его создания.
     *
     * @param index полное имя index
     * @return {@code true}, если index существует
     * @throws IOException если запрос завершился ошибкой ввода-вывода
     */
    public boolean indexExists(String index) throws IOException {
        return client.indices().exists(e -> e.index(index)).value();
    }

    /**
     * Проверяет существование composable index template.
     *
     * @param name полное имя template, включая prefix и версию
     * @return {@code true}, если template зарегистрирован
     * @throws IOException если запрос завершился ошибкой ввода-вывода
     */
    public boolean templateExists(String name) throws IOException {
        BooleanResponse response = client.indices().existsIndexTemplate(e -> e.name(name));
        return response.value();
    }

    /**
     * Выполняет realtime GET конкретного документа без PIT и без вывода payload в журнал.
     *
     * @param index concrete index, содержащий документ
     * @param id идентификатор документа
     * @return ответ с признаком found, метаданными concurrency control и JsonNode source при наличии документа
     * @throws IOException если запрос или чтение source завершилось ошибкой ввода-вывода
     */
    public GetResponse<JsonNode> get(String index, String id) throws IOException {
        return client.get(g -> g.index(index).id(id).realtime(true), JsonNode.class);
    }

    /**
     * Считает все документы с точным track_total_hits вместо оценки по ограниченной выборке.
     *
     * @param index index или alias, по которому выполняется count
     * @return точное число найденных документов
     * @throws IOException если search завершился ошибкой ввода-вывода
     */
    public long count(String index) throws IOException {
        SearchResponse<Void> response =
                client.search(s -> s.index(index).size(0).trackTotalHits(t -> t.enabled(true)), Void.class);
        return response.hits().total().value();
    }

    /**
     * Возвращает небольшую тестовую страницу документов без логирования их содержимого.
     *
     * @param index index или alias для поиска
     * @return ответ с точным total hits и не более чем 100 JsonNode documents
     * @throws IOException если search или чтение documents завершилось ошибкой ввода-вывода
     */
    public SearchResponse<JsonNode> search(String index) throws IOException {
        return client.search(s -> s.index(index).size(100).trackTotalHits(t -> t.enabled(true)), JsonNode.class);
    }

    /**
     * Создаёт PIT на 30 секунд и запрещает частичное создание, чтобы тест не принял неполный набор indices за
     * полноценный снимок. Вызывающий код обязан удалить PIT через deletePit в finally.
     *
     * @param indices concrete indices или aliases, образующие один снимок чтения
     * @return PIT id и статистика shards, необходимые для последующего search
     * @throws IOException если создание PIT завершилось ошибкой ввода-вывода
     */
    public CreatePitResponse createPit(String... indices) throws IOException {
        return client.createPit(
                p -> p.index(List.of(indices)).keepAlive(t -> t.time("30s")).allowPartialPitCreation(false));
    }

    /**
     * Возвращает административный список pending tasks для проверки доступности соответствующего API.
     *
     * @return текущие cluster pending tasks без пользовательских документов
     * @throws IOException если запрос завершился ошибкой ввода-вывода
     */
    public PendingTasksResponse pendingTasks() throws IOException {
        return client.cluster().pendingTasks();
    }

    /**
     * Явно освобождает PIT, созданный createPit.
     *
     * @param pitId идентификатор PIT, который больше не должен удерживать ресурсы кластера
     * @throws IOException если удаление PIT завершилось ошибкой ввода-вывода
     */
    public void deletePit(String pitId) throws IOException {
        client.deletePit(d -> d.pitId(pitId));
    }

    /**
     * Читает список активных PIT для проверки создания и явного освобождения ресурсов.
     *
     * @return активные PIT с их метаданными
     * @throws IOException если запрос завершился ошибкой ввода-вывода
     */
    public GetAllPitsResponse allPits() throws IOException {
        return client.getAllPits();
    }

    /**
     * Читает aliases по имени и возвращает их concrete indices и определения.
     *
     * @param alias имя alias или допустимый API pattern
     * @return отображение concrete index -> его aliases и настройки
     * @throws IOException если чтение aliases завершилось ошибкой ввода-вывода
     */
    public GetAliasResponse aliases(String alias) throws IOException {
        return client.indices().getAlias(a -> a.name(alias));
    }

    /**
     * Проверяет, связан ли конкретный index с alias, не создавая связь.
     *
     * @param index concrete index, для которого проверяется membership
     * @param alias имя alias
     * @return {@code true}, если alias существует на указанном index
     * @throws IOException если запрос завершился ошибкой ввода-вывода
     */
    public boolean aliasExists(String index, String alias) throws IOException {
        BooleanResponse response =
                client.indices().existsAlias(a -> a.index(index).name(alias));
        return response.value();
    }

    /**
     * Читает root properties mapping конкретного index для проверок strict/dynamic и типов полей.
     *
     * @param index concrete index
     * @return отображение имя поля -> его mapping property
     * @throws IOException если чтение mapping завершилось ошибкой ввода-вывода
     */
    public Map<String, Property> getMapping(String index) throws IOException {
        return client.indices()
                .getMapping(m -> m.index(index))
                .get(index)
                .mappings()
                .properties();
    }
}
