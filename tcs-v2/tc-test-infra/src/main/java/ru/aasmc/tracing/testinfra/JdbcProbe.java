package ru.aasmc.tracing.testinfra;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Вспомогательные запросы для проверок под суперпользователем контейнера, на соединениях, независимых от
 * {@code DataSource} приложения. Сессии работают с {@code TimeZone = UTC}, поэтому отрисованные метки времени
 * (например, {@code pg_get_expr} границ партиций) не зависят от зоны JVM по умолчанию. Все операторы идут через
 * шаблон с именованными параметрами; голый {@link #dataSource()} открыт только для одноконнекционных фикстур
 * (блокировки, настройки сессии).
 */
public final class JdbcProbe {

    private final DataSource dataSource;
    private final NamedParameterJdbcTemplate jdbc;

    private JdbcProbe(DataSource dataSource) {
        this.dataSource = dataSource;
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    public static JdbcProbe superuser() {
        return Holder.INSTANCE;
    }

    /** Пул пробника — только для одноконнекционных фикстур (блокировки, настройки сессии), не для запросов. */
    public DataSource dataSource() {
        return dataSource;
    }

    public <T> T scalar(Class<T> type, String sql) {
        return scalar(type, sql, Map.of());
    }

    public <T> T scalar(Class<T> type, String sql, Map<String, ?> params) {
        return jdbc.queryForObject(sql, params, type);
    }

    /** Один столбец {@code timestamptz} как {@link Instant} или {@code null}, если значение {@code NULL}. */
    public Instant instant(String sql, Map<String, ?> params) {
        Timestamp timestamp = scalar(Timestamp.class, sql, params);
        return timestamp == null ? null : timestamp.toInstant();
    }

    /** Первый (текстовый) столбец каждой строки — например, строки плана {@code EXPLAIN}. */
    public List<String> strings(String sql, Map<String, ?> params) {
        return jdbc.queryForList(sql, params, String.class);
    }

    /** Строки запроса как карты «столбец → значение». */
    public List<Map<String, Object>> rows(String sql, Map<String, ?> params) {
        return jdbc.queryForList(sql, params);
    }

    /** Оператор без результата (DDL, DML). */
    public void update(String sql, Map<String, ?> params) {
        jdbc.update(sql, params);
    }

    /** Роль-владелец {@code schema.table} или {@code null}, если таблицы нет. */
    public String tableOwner(String schema, String table) {
        List<String> owners = jdbc.queryForList(
                "SELECT tableowner FROM pg_tables WHERE schemaname = :schema AND tablename = :table",
                Map.of("schema", schema, "table", table),
                String.class);
        return owners.isEmpty() ? null : owners.getFirst();
    }

    /** Число строк {@code tc.span} с данным идентификатором трейса. */
    public long spanCount(UUID traceId) {
        return Objects.requireNonNull(
                scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.span WHERE trace_id = :traceId",
                        Map.of("traceId", traceId)),
                "count(*) returned no row");
    }

    /** Строки индекса атрибутов трейсов с данным идентификатором трейса, упорядоченные по ключу и значению. */
    public List<Map<String, Object>> attributeRows(UUID traceId) {
        return rows("""
                SELECT received_at, start_time, span_id, trace_id, key, value FROM tc.trace_attribute
                WHERE trace_id = :traceId ORDER BY key, value
                """, Map.of("traceId", traceId));
    }

    /** Партиции таблицы данных, записанные в {@code tc.data_partition}, от старых к новым. */
    public List<Partition> partitions(String parent) {
        return jdbc.query(
                """
                SELECT partition_name, lower_bound, upper_bound FROM tc.data_partition
                WHERE parent_table = :parent ORDER BY lower_bound
                """,
                Map.of("parent", parent),
                (row, index) -> new Partition(
                        row.getString("partition_name"),
                        row.getTimestamp("lower_bound").toInstant(),
                        row.getTimestamp("upper_bound").toInstant()));
    }

    /** Строка {@code tc.resource} с данным хешем или {@code null}, если её нет. */
    public Map<String, Object> resource(long hash) {
        List<Map<String, Object>> rows = rows("""
                SELECT resource_hash, first_seen_at, last_seen_at, schema_url, attributes
                FROM tc.resource WHERE resource_hash = :hash
                """, Map.of("hash", hash));
        return rows.isEmpty() ? null : rows.getFirst();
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
        // PgJDBC ставит зону сессии по умолчанию JVM, а TCS работает в UTC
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
