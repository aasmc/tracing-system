package ru.aasmc.tracing.testinfra;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Helper queries for assertions as the container superuser, on connections that are independent of the
 * application's {@code DataSource}. Sessions
 * run with {@code TimeZone = UTC}, so rendered timestamps ({@code pg_get_expr} of partition bounds, {@code ::date}
 * casts) do not depend on the JVM's default zone.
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

    /** Owner role of {@code schema.table}, or {@code null} if the table does not exist. */
    public String tableOwner(String schema, String table) {
        List<String> owners = jdbc.queryForList(
                "SELECT tableowner FROM pg_tables WHERE schemaname = ? AND tablename = ?", String.class, schema, table);
        return owners.isEmpty() ? null : owners.getFirst();
    }

    private static DataSource dataSource(String user, String password) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(TcContainers.postgres().getJdbcUrl());
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(4);
        config.setPoolName("tc-test-probe-" + user);
        // PgJDBC sets the session TimeZone to the JVM default zone; TCS works in UTC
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
