package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;
import ru.aasmc.tracing.collector.persistence.AttributeKeyRepository;

/**
 * Список ключей атрибутов, закэшированный на {@code tcs.query.attribute-keys-cache-ttl}: автодополнение и
 * пометка {@code seenInWindow} спрашивают его на каждый запрос, а полный composite key stream не нужно повторять
 * без необходимости. Время читается из бина {@code Clock}, поэтому тесты управляют сроком кэша.
 */
@Component
class AttributeKeysCache {

    private final AttributeKeyRepository repository;
    private final Duration ttl;
    private final Clock clock;

    private List<String> cached = List.of();
    private Instant expiresAt = Instant.MIN;

    AttributeKeysCache(AttributeKeyRepository repository, QueryProperties properties, Clock clock) {
        this.repository = repository;
        this.ttl = properties.attributeKeysCacheTtl();
        this.clock = clock;
    }

    /** Различные ключи по возрастанию; в пределах TTL ответ может отставать от только что записанных ключей. */
    synchronized List<String> keys() {
        Instant now = clock.instant();
        if (now.isBefore(expiresAt)) {
            return cached;
        }
        cached = repository.keysSeen();
        expiresAt = now.plus(ttl);
        return cached;
    }
}
