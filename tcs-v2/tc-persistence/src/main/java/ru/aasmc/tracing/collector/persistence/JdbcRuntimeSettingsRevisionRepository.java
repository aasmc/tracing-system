package ru.aasmc.tracing.collector.persistence;

import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Атомарное обновление единственной строки ревизии настроек. */
@Repository
public class JdbcRuntimeSettingsRevisionRepository implements RuntimeSettingsRevisionRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcRuntimeSettingsRevisionRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public long increment() {
        return Objects.requireNonNull(
                jdbc.queryForObject("""
                        UPDATE tc.runtime_settings_revision SET revision = revision + 1
                        WHERE singleton = true RETURNING revision
                        """, Map.of(), Long.class), "runtime settings revision row is missing");
    }

    @Override
    public long current() {
        return Objects.requireNonNull(
                jdbc.queryForObject(
                        "SELECT revision FROM tc.runtime_settings_revision WHERE singleton = true",
                        Map.of(),
                        Long.class),
                "runtime settings revision row is missing");
    }
}
