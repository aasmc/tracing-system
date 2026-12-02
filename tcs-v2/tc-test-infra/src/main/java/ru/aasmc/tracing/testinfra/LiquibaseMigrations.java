package ru.aasmc.tracing.testinfra;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import liquibase.exception.LiquibaseException;
import liquibase.integration.spring.SpringLiquibase;
import org.springframework.core.io.DefaultResourceLoader;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Строит схему в точности так, как это делает продакшн:
 *
 * <ol>
 *   <li>выполняет {@code testinfra/iac-bootstrap.sql} под суперпользователем: роли и пустую схему {@code tc}
 *       (владелец {@code tc_owner}), которые в продакшне создаёт инфраструктура как код;
 *   <li>выполняет настоящий ченджлог {@value #CHANGE_LOG} из {@code tc-schema-changelog} под
 *       {@code tc_migrator}, с тем же Hikari {@code connection-init-sql: SET ROLE tc_owner} и теми же настройками
 *       Liquibase, что и в {@code application.yaml} модуля {@code tc-schema-migrator}.
 * </ol>
 *
 * Выполняется не более одного раза на JVM. Тестовые контексты устанавливают
 * {@code spring.liquibase.enabled=false}, как это делают сервисы.
 */
public final class LiquibaseMigrations {

    public static final String CHANGE_LOG = "classpath:db/changelog/db.changelog-master.yaml";
    public static final String SCHEMA = "tc";
    public static final String MIGRATOR_USER = "tc_migrator";
    private static final String BOOTSTRAP_SCRIPT = "testinfra/iac-bootstrap.sql";

    private static boolean applied;

    private LiquibaseMigrations() {}

    static synchronized void applyOnce(PostgreSQLContainer postgres) {
        if (applied) {
            return;
        }
        runBootstrap(postgres);
        runLiquibase(postgres);
        applied = true;
    }

    /** Пароль тестовой роли, созданной загрузочным скриптом (имя роли = пароль). */
    public static String passwordOf(String role) {
        return role;
    }

    private static void runBootstrap(PostgreSQLContainer postgres) {
        String sql = readClasspath(BOOTSTRAP_SCRIPT);
        try (Connection connection = DriverManager.getConnection(
                        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute(
                    sql); // PgJDBC выполняет многооператорную строку за один обход простого протокола запросов
        } catch (SQLException e) {
            throw new IllegalStateException("Infrastructure bootstrap failed", e);
        }
    }

    private static void runLiquibase(PostgreSQLContainer postgres) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(postgres.getJdbcUrl());
        config.setUsername(MIGRATOR_USER);
        config.setPassword(passwordOf(MIGRATOR_USER));
        config.setMaximumPoolSize(2);
        config.setConnectionInitSql("SET ROLE tc_owner");
        config.setPoolName("tc-test-migrator");
        try (HikariDataSource dataSource = new HikariDataSource(config)) {
            SpringLiquibase liquibase = new SpringLiquibase();
            liquibase.setDataSource(dataSource);
            liquibase.setResourceLoader(new DefaultResourceLoader(LiquibaseMigrations.class.getClassLoader()));
            liquibase.setChangeLog(CHANGE_LOG);
            liquibase.setDefaultSchema(SCHEMA);
            liquibase.setLiquibaseSchema(SCHEMA);
            liquibase.setAnalyticsEnabled(false);
            liquibase.afterPropertiesSet();
        } catch (LiquibaseException e) {
            throw new IllegalStateException("Liquibase migration failed", e);
        }
    }

    private static String readClasspath(String path) {
        try (InputStream in = LiquibaseMigrations.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Missing classpath resource " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
