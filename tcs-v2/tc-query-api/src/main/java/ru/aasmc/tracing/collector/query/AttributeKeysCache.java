package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;
import ru.aasmc.tracing.collector.persistence.AttributeKeyRepository;

/**
 * Список ключей атрибутов, закэшированный на {@code tcs.query.attribute-keys-cache-ttl}: автодополнение и
 * пометка {@code seenInWindow} спрашивают его на каждый запрос, а skip scan по индексу — самый дорогой из
 * небольших запросов модуля. Время читается из бина {@code Clock}, поэтому тесты управляют сроком кэша.
 */
@Component
class AttributeKeysCache {

    private final AttributeKeyRepository repository;
    private final QueryTransactions transactions;
    private final Duration ttl;
    private final Clock clock;

    private List<String> cached = List.of();
    private Instant expiresAt = Instant.MIN;

    AttributeKeysCache(
            AttributeKeyRepository repository,
            QueryTransactions transactions,
            QueryProperties properties,
            Clock clock) {
        this.repository = repository;
        this.transactions = transactions;
        this.ttl = properties.attributeKeysCacheTtl();
        this.clock = clock;
    }

    /** Различные ключи по возрастанию; в пределах TTL ответ может отставать от только что записанных ключей. */
    synchronized List<String> keys() {
        Instant now = clock.instant();
        if (now.isBefore(expiresAt)) {
            return cached;
        }
        cached = transactions.read(repository::keysSeen);
        expiresAt = now.plus(ttl);
        return cached;
    }
}
