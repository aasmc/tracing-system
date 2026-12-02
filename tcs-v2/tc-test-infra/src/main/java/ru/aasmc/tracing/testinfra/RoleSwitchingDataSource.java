package ru.aasmc.tracing.testinfra;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Принимает роль {@link TestRoles} текущего потока на каждом выданном соединении, поэтому соединения из пула
 * никогда не проносят роль одного теста в другой; без роли сессионная роль сбрасывается на пользователя входа.
 */
public final class RoleSwitchingDataSource extends DelegatingDataSource {

    public RoleSwitchingDataSource(DataSource target) {
        super(target);
    }

    @Override
    public Connection getConnection() throws SQLException {
        Connection connection = super.getConnection();
        String role = TestRoles.current();
        try (Statement statement = connection.createStatement()) {
            statement.execute(role == null ? "RESET ROLE" : "SET ROLE " + role);
        }
        return connection;
    }
}
