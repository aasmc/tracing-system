package ru.aasmc.tracing.collector.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsWidget;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/** JDBC-адаптер настроек виджетов; позиция критерия — его индекс в неизменяемом доменном списке. */
@Repository
public class JdbcAnalyticsWidgetRepository implements AnalyticsWidgetRepository {

    private static final String SELECT_ALL = """
            SELECT id, name, metric_type, definition_name, group_by_key, position, enabled, version,
                   created_at, updated_at
            FROM tc.analytics_widget
            ORDER BY position, id
            """;
    private static final String SELECT_BY_ID = """
            SELECT id, name, metric_type, definition_name, group_by_key, position, enabled, version,
                   created_at, updated_at
            FROM tc.analytics_widget
            WHERE id = :id
            """;
    private static final String INSERT = """
            INSERT INTO tc.analytics_widget
                (id, name, metric_type, definition_name, group_by_key, position, enabled, version,
                 created_at, updated_at)
            VALUES (:id, :name, :metricType, :definitionName, :groupByKey, :position, :enabled, :version,
                    :createdAt, :updatedAt)
            """;
    private static final String UPDATE = """
            UPDATE tc.analytics_widget
            SET name = :name, metric_type = :metricType, definition_name = :definitionName,
                group_by_key = :groupByKey, position = :position, enabled = :enabled,
                version = :version, updated_at = :updatedAt
            WHERE id = :id AND version = :expectedVersion
            """;
    private static final String CRITERIA = """
            SELECT key, value FROM tc.analytics_widget_criterion WHERE widget_id = :id ORDER BY position
            """;
    private static final String INSERT_CRITERION = """
            INSERT INTO tc.analytics_widget_criterion (widget_id, position, key, value)
            VALUES (:id, :position, :key, :value)
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcAnalyticsWidgetRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<AnalyticsWidget> findAll() {
        return jdbc.query(SELECT_ALL, Map.of(), this::mapWidget);
    }

    @Override
    public Optional<AnalyticsWidget> findById(UUID id) {
        return jdbc.query(SELECT_BY_ID, Map.of("id", id), this::mapWidget).stream()
                .findFirst();
    }

    @Override
    public void insert(AnalyticsWidget widget) {
        jdbc.update(INSERT, parameters(widget));
        insertCriteria(widget);
    }

    @Override
    public boolean update(AnalyticsWidget widget, long expectedVersion) {
        MapSqlParameterSource parameters = parameters(widget).addValue("expectedVersion", expectedVersion);
        if (jdbc.update(UPDATE, parameters) == 0) {
            return false;
        }
        jdbc.update("DELETE FROM tc.analytics_widget_criterion WHERE widget_id = :id", Map.of("id", widget.id()));
        insertCriteria(widget);
        return true;
    }

    @Override
    public boolean delete(UUID id, long expectedVersion) {
        return jdbc.update(
                        "DELETE FROM tc.analytics_widget WHERE id = :id AND version = :expectedVersion",
                        Map.of("id", id, "expectedVersion", expectedVersion))
                > 0;
    }

    private AnalyticsWidget mapWidget(ResultSet rows, int rowNum) throws SQLException {
        UUID id = rows.getObject("id", UUID.class);
        return new AnalyticsWidget(
                id,
                rows.getString("name"),
                AnalyticsMetricType.valueOf(rows.getString("metric_type")),
                rows.getString("definition_name"),
                rows.getString("group_by_key"),
                rows.getInt("position"),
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

    private void insertCriteria(AnalyticsWidget widget) {
        SqlParameterSource[] batch = new SqlParameterSource[widget.criteria().size()];
        for (int index = 0; index < batch.length; index++) {
            KeyValue criterion = widget.criteria().get(index);
            batch[index] = new MapSqlParameterSource()
                    .addValue("id", widget.id())
                    .addValue("position", index)
                    .addValue("key", criterion.key())
                    .addValue("value", criterion.value());
        }
        if (batch.length > 0) {
            jdbc.batchUpdate(INSERT_CRITERION, batch);
        }
    }

    private static MapSqlParameterSource parameters(AnalyticsWidget widget) {
        return new MapSqlParameterSource()
                .addValue("id", widget.id())
                .addValue("name", widget.name())
                .addValue("metricType", widget.metricType().name())
                .addValue("definitionName", widget.definitionName())
                .addValue("groupByKey", widget.groupByKey())
                .addValue("position", widget.position())
                .addValue("enabled", widget.enabled())
                .addValue("version", widget.version())
                .addValue("createdAt", Timestamp.from(widget.createdAt()))
                .addValue("updatedAt", Timestamp.from(widget.updatedAt()));
    }
}
