package ru.aasmc.tracing.testinfra;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Вспомогательные запросы для утверждений под суперпользователем контейнера, на соединениях, независимых от
 * {@code DataSource} приложения. Сессии работают с {@code TimeZone = UTC}, поэтому отображаемые метки времени
 * ({@code pg_get_expr} границ партиций, приведения {@code ::date}) не зависят от часового пояса JVM по умолчанию.
 */
public final class JdbcProbe {

    private final JdbcTemplate jdbc;

    private JdbcProbe(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    public static JdbcProbe superuser() {
        return Holder.INSTANCE;
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }

    public <T> T scalar(Class<T> type, String sql, Object... args) {
        return jdbc.queryForObject(sql, type, args);
    }

    /** Один столбец {@code timestamptz} как {@link Instant} или {@code null}, если значение {@code NULL}. */
    public Instant instant(String sql, Object... args) {
        java.sql.Timestamp timestamp = scalar(java.sql.Timestamp.class, sql, args);
        return timestamp == null ? null : timestamp.toInstant();
    }

    /** Роль-владелец {@code schema.table} или {@code null}, если таблица не существует. */
    public String tableOwner(String schema, String table) {
        List<String> owners = jdbc.queryForList(
                "SELECT tableowner FROM pg_tables WHERE schemaname = ? AND tablename = ?", String.class, schema, table);
        return owners.isEmpty() ? null : owners.getFirst();
    }

    /** Число строк {@code tc.span} с данным идентификатором трейса. */
    public long spanCount(UUID traceId) {
        return scalar(Long.class, "SELECT count(*) FROM tc.span WHERE trace_id = ?", traceId);
    }

    /** Строки индекса атрибутов трейсов с данным идентификатором трейса, упорядоченные по ключу и значению. */
    public List<Map<String, Object>> attributeRows(UUID traceId) {
        return jdbc.queryForList("""
                SELECT received_at, start_time, span_id, trace_id, key, value FROM tc.trace_attribute
                WHERE trace_id = ? ORDER BY key, value
                """, traceId);
    }

    /** Партиции таблицы данных, записанные в {@code tc.data_partition}, от старых к новым. */
    public List<Partition> partitions(String parent) {
        return jdbc.query(
                """
                SELECT partition_name, lower_bound, upper_bound FROM tc.data_partition
                WHERE parent_table = ? ORDER BY lower_bound
                """,
                (row, index) -> new Partition(
                        row.getString("partition_name"),
                        row.getTimestamp("lower_bound").toInstant(),
                        row.getTimestamp("upper_bound").toInstant()),
                parent);
    }

    /** Строка {@code tc.resource} с данным хешем или {@code null}, если её нет. */
    public Map<String, Object> resource(long hash) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT resource_hash, first_seen_at, last_seen_at, schema_url, attributes
                FROM tc.resource WHERE resource_hash = ?
                """, hash);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** Вывод {@code EXPLAIN} оператора — по одной строке плана на элемент. */
    public List<String> explain(String sql, Object... params) {
        return jdbc.queryForList("EXPLAIN " + sql, String.class, params);
    }

    /**
     * Партиция таблицы данных с её границами.
     *
     * @param name имя таблицы партиции
     * @param lowerBound начало диапазона партиции, включительно
     * @param upperBound конец диапазона партиции, исключительно
     */
    public record Partition(String name, Instant lowerBound, Instant upperBound) {}

    private static DataSource dataSource(String user, String password) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(TcContainers.postgres().getJdbcUrl());
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(4);
        config.setPoolName("tc-test-probe-" + user);
        // PgJDBC устанавливает TimeZone сессии в часовой пояс JVM по умолчанию; TCS работает в UTC
        config.setConnectionInitSql("SET TIME ZONE 'UTC'");
        HikariDataSource dataSource = new HikariDataSource(config);
        Runtime.getRuntime().addShutdownHook(new Thread(dataSource::close, "tc-test-probe-close-" + user));
        return dataSource;
    }

    private static final class Holder {
        static final PostgreSQLContainer POSTGRES = TcContainers.postgres();
        static final JdbcProbe INSTANCE = new JdbcProbe(dataSource(POSTGRES.getUsername(), POSTGRES.getPassword()));
    }
}
