package ru.aasmc.tracing.testinfra.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.LiquibaseMigrations;
import ru.aasmc.tracing.testinfra.TcContainers;

@InfraIT
class TcContainersIT {

    private final DataSource dataSource;
    private final NamedParameterJdbcTemplate jdbc;

    TcContainersIT(DataSource dataSource, NamedParameterJdbcTemplate jdbc) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
    }

    @Test
    @DisplayName("DataSource контекста подключён к контейнеру PostgreSQL 18 через @ServiceConnection")
    void given_context_when_queryingServerVersion_then_postgres18() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            assertThat(connection.getMetaData().getURL())
                    .isEqualTo(TcContainers.postgres().getJdbcUrl());
        }
        assertThat(jdbc.queryForObject("SHOW server_version", Map.of(), String.class))
                .startsWith("18.");
        assertThat(jdbc.queryForObject("SELECT current_database()", Map.of(), String.class))
                .isEqualTo(TcContainers.DATABASE);
    }

    @Test
    @DisplayName("uuidv7() существует и возвращает UUID версии 7")
    void given_postgres18_when_callingUuidv7_then_version7() {
        UUID id = jdbc.queryForObject("SELECT uuidv7()", Map.of(), UUID.class);

        assertThat(id).isNotNull();
        assertThat(id.version()).isEqualTo(7);
    }

    @Test
    @DisplayName("схема tc и таблицы Liquibase существуют и принадлежат tc_owner")
    void given_liquibaseMigrations_when_inspectingCatalog_then_trackingTablesOwnedByTcOwner() {
        JdbcProbe probe = JdbcProbe.superuser();

        assertThat(probe.scalar(String.class, "SELECT nspowner::regrole::text FROM pg_namespace WHERE nspname = 'tc'"))
                .isEqualTo("tc_owner");
        assertThat(probe.tableOwner(LiquibaseMigrations.SCHEMA, "databasechangelog"))
                .isEqualTo("tc_owner");
        assertThat(probe.tableOwner(LiquibaseMigrations.SCHEMA, "databasechangeloglock"))
                .isEqualTo("tc_owner");
        assertThat(probe.tableOwner("public", "databasechangelog")).isNull();
    }

    @Test
    @DisplayName("инфраструктурные роли существуют; член tc_owner только tc_migrator")
    void given_iacBootstrap_when_inspectingRoles_then_ownerMembershipOnlyForMigrator() {
        JdbcProbe probe = JdbcProbe.superuser();

        assertThat(probe.strings("SELECT rolname FROM pg_roles WHERE rolname LIKE 'tc\\_%' ORDER BY rolname", Map.of()))
                .containsExactly("tc_ingester", "tc_migrator", "tc_owner", "tc_query");
        assertThat(probe.scalar(Boolean.class, "SELECT rolcanlogin FROM pg_roles WHERE rolname = 'tc_owner'"))
                .isFalse();
        assertThat(probe.strings("""
                        SELECT m.rolname FROM pg_auth_members am
                        JOIN pg_roles r ON r.oid = am.roleid JOIN pg_roles m ON m.oid = am.member
                        WHERE r.rolname = 'tc_owner' ORDER BY m.rolname
                        """, Map.of())).containsExactly("tc_migrator");
    }
}
