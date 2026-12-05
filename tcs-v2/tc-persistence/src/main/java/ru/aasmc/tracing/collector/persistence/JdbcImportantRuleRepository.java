package ru.aasmc.tracing.collector.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRetention;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/** JDBC-адаптер правил важности; критерии сохраняются в порядке доменного списка. */
@Repository
public class JdbcImportantRuleRepository implements ImportantRuleRepository {

    private static final String SELECT_ALL = """
            SELECT id, name, retention_seconds, enabled, version, created_at, updated_at
            FROM tc.important_rule
            ORDER BY name, id
            """;
    private static final String SELECT_BY_ID = """
            SELECT id, name, retention_seconds, enabled, version, created_at, updated_at
            FROM tc.important_rule
            WHERE id = :id
            """;
    private static final String INSERT = """
            INSERT INTO tc.important_rule
                (id, name, retention_seconds, enabled, version, created_at, updated_at)
            VALUES (:id, :name, :retentionSeconds, :enabled, :version, :createdAt, :updatedAt)
            """;
    private static final String UPDATE = """
            UPDATE tc.important_rule
            SET name = :name, retention_seconds = :retentionSeconds, enabled = :enabled,
                version = :version, updated_at = :updatedAt
            WHERE id = :id AND version = :expectedVersion
            """;
    private static final String CRITERIA = """
            SELECT key, value FROM tc.important_rule_criterion WHERE rule_id = :id ORDER BY position
            """;
    private static final String INSERT_CRITERION = """
            INSERT INTO tc.important_rule_criterion (rule_id, position, key, value)
            VALUES (:id, :position, :key, :value)
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcImportantRuleRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<ImportantTraceRule> findAll() {
        return jdbc.query(SELECT_ALL, Map.of(), this::mapRule);
    }

    @Override
    public Optional<ImportantTraceRule> findById(UUID id) {
        return jdbc.query(SELECT_BY_ID, Map.of("id", id), this::mapRule).stream()
                .findFirst();
    }

    @Override
    public void insert(ImportantTraceRule rule) {
        jdbc.update(INSERT, parameters(rule));
        insertCriteria(rule);
    }

    @Override
    public boolean update(ImportantTraceRule rule, long expectedVersion) {
        if (jdbc.update(UPDATE, parameters(rule).addValue("expectedVersion", expectedVersion)) == 0) {
            return false;
        }
        jdbc.update("DELETE FROM tc.important_rule_criterion WHERE rule_id = :id", Map.of("id", rule.id()));
        insertCriteria(rule);
        return true;
    }

    @Override
    public boolean delete(UUID id, long expectedVersion) {
        return jdbc.update(
                        "DELETE FROM tc.important_rule WHERE id = :id AND version = :expectedVersion",
                        Map.of("id", id, "expectedVersion", expectedVersion))
                > 0;
    }

    private ImportantTraceRule mapRule(ResultSet rows, int rowNum) throws SQLException {
        UUID id = rows.getObject("id", UUID.class);
        return new ImportantTraceRule(
                id,
                rows.getString("name"),
                new ImportantTraceRetention(Duration.ofSeconds(rows.getLong("retention_seconds"))),
                rows.getBoolean("enabled"),
                rows.getLong("version"),
                rows.getTimestamp("created_at").toInstant(),
                rows.getTimestamp("updated_at").toInstant(),
                criteria(id));
    }

    private List<KeyValue> criteria(UUID id) {
        return jdbc.query(
                CRITERIA,
                Map.of("id", id),
                (rows, index) -> new KeyValue(rows.getString("key"), rows.getString("value")));
    }

    private void insertCriteria(ImportantTraceRule rule) {
        SqlParameterSource[] batch = new SqlParameterSource[rule.criteria().size()];
        for (int index = 0; index < batch.length; index++) {
            KeyValue criterion = rule.criteria().get(index);
            batch[index] = new MapSqlParameterSource()
                    .addValue("id", rule.id())
                    .addValue("position", index)
                    .addValue("key", criterion.key())
                    .addValue("value", criterion.value());
        }
        if (batch.length > 0) {
            jdbc.batchUpdate(INSERT_CRITERION, batch);
        }
    }

    private static MapSqlParameterSource parameters(ImportantTraceRule rule) {
        return new MapSqlParameterSource()
                .addValue("id", rule.id())
                .addValue("name", rule.name())
                .addValue("retentionSeconds", rule.retention().toSeconds())
                .addValue("enabled", rule.enabled())
                .addValue("version", rule.version())
                .addValue("createdAt", Timestamp.from(rule.createdAt()))
                .addValue("updatedAt", Timestamp.from(rule.updatedAt()));
    }
}
