package ru.aasmc.tracing.collector.persistence;

import java.util.List;
import java.util.function.Function;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

/** Именованные массивы-колонки одного оператора: по одному {@code add} на колонку списка {@code unnest}. */
final class JdbcColumns<T> {

    private final List<T> rows;
    private final MapSqlParameterSource parameters = new MapSqlParameterSource();

    JdbcColumns(List<T> rows) {
        this.rows = rows;
    }

    JdbcColumns<T> add(String name, String elementType, Function<T, ?> column) {
        parameters.addValue(name, JdbcArrays.of(elementType, mapped(rows, column)));
        return this;
    }

    /** Скалярный параметр того же оператора (например, общая метка времени). */
    JdbcColumns<T> addValue(String name, Object value) {
        parameters.addValue(name, value);
        return this;
    }

    MapSqlParameterSource parameters() {
        return parameters;
    }

    private static <T, R> Object[] mapped(List<T> rows, Function<T, R> mapper) {
        return rows.stream().map(mapper).toArray();
    }
}
