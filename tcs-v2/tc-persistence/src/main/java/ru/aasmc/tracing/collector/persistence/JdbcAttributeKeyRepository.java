package ru.aasmc.tracing.collector.persistence;

import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * JDBC-адаптер {@link AttributeKeyRepository}: рекурсивный skip scan по индексу атрибутов.
 *
 * <p>Сканирование идёт без границы по времени приёма и потому затрагивает все хранимые партиции — по одному
 * обращению к индексу на каждый различный ключ в каждой партиции; с несколькими десятками ключей это занимает
 * миллисекунды.
 */
@Repository
public class JdbcAttributeKeyRepository implements AttributeKeyRepository {

    private static final String KEYS_SEEN = """
            WITH RECURSIVE seen(key) AS (
                (SELECT key FROM tc.trace_attribute ORDER BY key LIMIT 1)
                UNION ALL
                SELECT (SELECT a.key FROM tc.trace_attribute a WHERE a.key > s.key ORDER BY a.key LIMIT 1)
                FROM seen s
                WHERE s.key IS NOT NULL
            )
            SELECT key FROM seen WHERE key IS NOT NULL
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcAttributeKeyRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<String> keysSeen() {
        return jdbc.queryForList(KEYS_SEEN, Map.of(), String.class);
    }
}
