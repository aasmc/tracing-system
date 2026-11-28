package ru.aasmc.tracing.collector.persistence.config;

import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The configuration revision: one number that every configuration change increments. The services compare it with
 * the revision of the configuration they loaded and reload only when it has changed, so noticing a change costs one
 * single-row query.
 */
@Repository
public class ConfigRevisionRepository {

    private static final String SELECT_REVISION = "SELECT revision FROM tc.config_revision WHERE id = 1";
    private static final String INCREMENT_REVISION = """
            UPDATE tc.config_revision SET revision = revision + 1, updated_at = now()
            WHERE id = 1
            RETURNING revision
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public ConfigRevisionRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The current revision. */
    public long current() {
        return jdbc.queryForObject(SELECT_REVISION, Map.of(), Long.class);
    }

    /**
     * Increments the revision and returns the new one; the row stays locked until the caller's transaction ends.
     * Only {@link ConfigChanges} calls it, as the first statement of every configuration change.
     */
    long increment() {
        return jdbc.queryForObject(INCREMENT_REVISION, Map.of(), Long.class);
    }
}
