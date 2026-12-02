package ru.aasmc.tracing.collector.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.SqlTypeValue;
import org.springframework.jdbc.core.support.AbstractSqlTypeValue;

/**
 * Массив PostgreSQL как именованный параметр: создаётся через {@code Connection.createArrayOf} на соединении
 * текущего вызова, поэтому работает и внутри транзакции.
 */
final class JdbcArrays {

    private JdbcArrays() {}

    static SqlTypeValue of(String elementType, Object[] elements) {
        return new AbstractSqlTypeValue() {
            @Override
            protected Object createTypeValue(Connection connection, int sqlType, @Nullable String typeName)
                    throws SQLException {
                return connection.createArrayOf(elementType, elements);
            }
        };
    }
}
