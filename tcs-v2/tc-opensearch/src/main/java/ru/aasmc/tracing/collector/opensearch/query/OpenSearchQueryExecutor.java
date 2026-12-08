package ru.aasmc.tracing.collector.opensearch.query;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Semaphore;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.core.CreatePitResponse;

/**
 * Создаёт ограниченные по числу сессии чтения OpenSearch. Один бизнес-запрос занимает один permit на весь PIT, а
 * курсоры критериев выполняются последовательно внутри сессии; поэтому восемь критериев не открывают восемь
 * одновременных запросов и не превышают общий предел query permits.
 */
public final class OpenSearchQueryExecutor {

    private final OpenSearchClient client;
    private final OpenSearchQueryExceptionTranslator translator;
    private final String timeout;
    private final String keepAlive;
    private final Semaphore permits;

    /**
     * Настраивает серверный таймаут, короткий keep_alive и общий предел одновременных чтений.
     *
     * @param client настроенный клиент приложения
     * @param timeout положительный серверный таймаут каждого search
     * @param queryPermits положительное число одновременных бизнес-запросов
     */
    public OpenSearchQueryExecutor(OpenSearchClient client, Duration timeout, int queryPermits) {
        this(client, new OpenSearchQueryExceptionTranslator(), timeout, queryPermits);
    }

    /** Создаёт исполнитель с отдельным преобразователем ошибок для функциональных проверок. */
    OpenSearchQueryExecutor(
            OpenSearchClient client,
            OpenSearchQueryExceptionTranslator translator,
            Duration timeout,
            int queryPermits) {
        if (timeout == null || timeout.isNegative() || timeout.isZero() || timeout.toMillis() < 1) {
            throw new IllegalArgumentException("OpenSearch query timeout must be at least one millisecond");
        }
        if (queryPermits < 1) {
            throw new IllegalArgumentException("OpenSearch query permits must be positive");
        }
        this.client = client;
        this.translator = translator;
        this.timeout = timeout.toMillis() + "ms";
        this.keepAlive = Math.max(1_000, timeout.toMillis()) + "ms";
        this.permits = new Semaphore(queryPermits, true);
    }

    /**
     * Открывает PIT ровно на указанных aliases с {@code allow_partial_pit_creation=false}. Пустой список и частичная
     * статистика shards отклоняются. При неуспехе после создания PIT выполняется очистка, permit всегда освобождается.
     * Сессию необходимо закрыть через try-with-resources в том же бизнес-запросе.
     *
     * @param aliases read aliases, необходимые этому бизнес-запросу
     * @return короткоживущая сессия с единственным PIT
     */
    public OpenSearchReadSession open(String... aliases) {
        List<String> requested = Arrays.stream(aliases).distinct().sorted().toList();
        if (requested.isEmpty() || requested.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("OpenSearch PIT requires non-empty aliases");
        }
        try {
            permits.acquire();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw translator.translate("acquire query permit", exception);
        }
        String pitId = null;
        try {
            CreatePitResponse response = client.createPit(
                    p -> p.index(requested).keepAlive(t -> t.time(keepAlive)).allowPartialPitCreation(false));
            pitId = response.pitId();
            OpenSearchReadSession.requireCompleteShards(response.shards());
            return new OpenSearchReadSession(client, translator, pitId, keepAlive, timeout, permits);
        } catch (IOException exception) {
            deleteAfterFailure(pitId);
            permits.release();
            throw translator.translate("create PIT", exception);
        } catch (RuntimeException exception) {
            deleteAfterFailure(pitId);
            permits.release();
            throw translator.translate("create PIT", exception);
        }
    }

    private void deleteAfterFailure(String pitId) {
        if (pitId == null) {
            return;
        }
        try {
            client.deletePit(d -> d.pitId(pitId));
        } catch (IOException | RuntimeException ignored) {
            // Основная ошибка создания сессии важнее; keep_alive ограничивает время жизни неподтверждённого PIT.
        }
    }
}
