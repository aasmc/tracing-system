package ru.aasmc.tracing.testinfra;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Принимает роль {@link TestRoles} текущего потока на каждом выданном соединении, поэтому соединения из пула
 * никогда не проносят роль одного теста в другой. Поток без явной роли получает роль по умолчанию, если она
 * задана (тесты ingester'а так гоняют фоновые потоки слушателя и планировщика под боевой {@code tc_ingester});
 * без неё сессионная роль сбрасывается на пользователя входа.
 */
public final class RoleSwitchingDataSource extends DelegatingDataSource {

    private final @Nullable String defaultRole;

    public RoleSwitchingDataSource(DataSource target) {
        this(target, null);
    }

    public RoleSwitchingDataSource(DataSource target, @Nullable String defaultRole) {
        super(target);
        this.defaultRole = defaultRole;
    }

    @Override
    public Connection getConnection() throws SQLException {
        Connection connection = super.getConnection();
        String role = TestRoles.current();
        if (role == null) {
            role = defaultRole;
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute(role == null ? "RESET ROLE" : "SET ROLE " + role);
        }
        return connection;
    }
}
