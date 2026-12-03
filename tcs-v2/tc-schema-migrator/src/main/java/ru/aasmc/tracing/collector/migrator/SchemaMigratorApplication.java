package ru.aasmc.tracing.collector.migrator;

import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** Точка входа {@code tc-schema-migrator}: запускает Liquibase-чейнджлоги схемы tc как Job. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class SchemaMigratorApplication {

    private static final Logger log = LoggerFactory.getLogger(SchemaMigratorApplication.class);

    private static final String ENSURE_FIRST_PARTITIONS = """
            SELECT tc.ensure_partitions(now() - make_interval(secs => :windowSeconds),
                                        now() + make_interval(secs => :aheadSeconds),
                                        make_interval(secs => :widthSeconds))
            """;

    public static void main(String[] args) {
        SpringApplication.run(SchemaMigratorApplication.class, args);
    }

    /**
     * Создаёт первые партиции сразу после применения чейнджлога, чтобы первый запуск ingester'а не гонялся с
     * пустой схемой. Идемпотентно: уже покрытые диапазоны пропускаются.
     */
    @Bean
    ApplicationRunner firstPartitions(NamedParameterJdbcTemplate jdbc, RetentionSettings retention) {
        return args -> {
            Integer created = Objects.requireNonNull(
                    jdbc.queryForObject(
                            ENSURE_FIRST_PARTITIONS,
                            Map.of(
                                    "windowSeconds", seconds(retention.window()),
                                    "aheadSeconds", seconds(retention.partitionsAhead()),
                                    "widthSeconds", seconds(retention.partitionWidth())),
                            Integer.class),
                    "ensure_partitions returned no row");
            log.info("First partitions after migration: {} created", created);
        };
    }

    /** Точная конверсия в секунды: {@code toMillis()} потерял бы субмиллисекундную ширину партиции. */
    private static double seconds(java.time.Duration duration) {
        return duration.getSeconds() + duration.getNano() / 1_000_000_000.0;
    }
}
