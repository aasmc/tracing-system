package ru.aasmc.tracing.collector.persistence;

import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * JDBC-адаптер {@link AttributeKeyRepository}: рекурсивный skip scan по индексу атрибутов.
 *
 * <p>Наивный {@code SELECT DISTINCT key} прочитал бы весь индекс целиком, а собственного «рыхлого» сканирования
 * индекса (loose index scan), которое сразу перескакивает к следующему различному значению, у PostgreSQL нет.
 * Рекурсивный CTE эмулирует его вручную. Якорь {@code (SELECT key … ORDER BY key LIMIT 1)} берёт минимальный
 * ключ одним спуском по B-дереву. Каждый шаг рекурсии выполняет коррелированный скалярный подзапрос
 * {@code (SELECT a.key FROM tc.trace_attribute a WHERE a.key > s.key ORDER BY a.key LIMIT 1)}: для каждой строки
 * {@code seen} это отдельный поиск по индексу (семантика lateral), поэтому стоимость запроса — O(k·log n) при
 * k различных ключах вместо O(n).
 *
 * <p>{@code LIMIT 1} обязан находиться внутри коррелированного подзапроса: плоский join
 * ({@code … JOIN tc.trace_attribute a ON a.key > s.key}) заставил бы планировщик построить hash join с полным
 * сканированием и потерять весь смысл. Условие строгое ({@code a.key > s.key}), поэтому шаги строго возрастают,
 * дубликаты невозможны и {@code UNION ALL} корректен — дедупликация {@code UNION} не нужна. Рекурсия
 * заканчивается сама: когда большего ключа нет, подзапрос возвращает NULL, условие {@code WHERE s.key IS NOT
 * NULL} в рекурсивном члене не даёт породить из него следующую строку, а внешний {@code WHERE key IS NOT NULL}
 * отфильтровывает терминальную NULL-строку из результата.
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
