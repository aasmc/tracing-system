package ru.aasmc.tracing.collector.persistence.config;

import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.config.RetentionTiers;

/**
 * How long trace data is kept, stored as the retention of each data table. Every FULL table (the full trace data)
 * keeps its rows {@code fullDataDays}. Every DIGEST table keeps its rows {@code fullDataDays + digestDays}: the
 * retention of every table counts from the time of the trace, so a digest kept {@code digestDays} after the full
 * data is gone is {@code fullDataDays + digestDays} old when it is deleted.
 */
@Repository
public class RetentionTiersRepository {

    private static final long SECONDS_PER_DAY = 86_400;

    private static final String SELECT_RETENTION_PER_TIER = """
            SELECT tier,
                   extract(epoch FROM min(retention))::bigint AS shortest_seconds,
                   extract(epoch FROM max(retention))::bigint AS longest_seconds
            FROM tc.retention_policy
            GROUP BY tier
            """;
    private static final String UPDATE_TIER = """
            UPDATE tc.retention_policy SET retention = make_interval(days => :days)
            WHERE tier = :tier
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public RetentionTiersRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The current tiers.
     *
     * @throws IllegalStateException if the tables of a tier have different retentions, a retention that is not a
     *     whole number of days, or no table at all; {@link #update} never stores such retentions, so they were
     *     changed by hand
     */
    public RetentionTiers current() {
        Map<String, Integer> daysByTier = new HashMap<>();
        jdbc.query(SELECT_RETENTION_PER_TIER, Map.of(), row -> {
            String tier = row.getString("tier");
            long shortest = row.getLong("shortest_seconds");
            long longest = row.getLong("longest_seconds");
            if (shortest != longest || longest % SECONDS_PER_DAY != 0) {
                throw new IllegalStateException("the " + tier + " tables must all keep the same whole number of days,"
                        + " but keep between " + shortest + " and " + longest + " seconds");
            }
            daysByTier.put(tier, (int) (longest / SECONDS_PER_DAY));
        });
        int fullDataDays = daysOf("FULL", daysByTier);
        return new RetentionTiers(fullDataDays, daysOf("DIGEST", daysByTier) - fullDataDays);
    }

    /**
     * Sets the retention of every table to {@code tiers}.
     *
     * @throws IllegalStateException if not called inside {@link ConfigChanges#apply}
     */
    public void update(RetentionTiers tiers) {
        ConfigChanges.requireActive();
        jdbc.update(UPDATE_TIER, Map.of("tier", "FULL", "days", tiers.fullDataDays()));
        jdbc.update(UPDATE_TIER, Map.of("tier", "DIGEST", "days", tiers.fullDataDays() + tiers.digestDays()));
    }

    private static int daysOf(String tier, Map<String, Integer> daysByTier) {
        Integer days = daysByTier.get(tier);
        if (days == null) {
            throw new IllegalStateException("no table has the " + tier + " tier");
        }
        return days;
    }
}
