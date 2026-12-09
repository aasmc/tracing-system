# Brief OS Phase 8.1 — remove legacy JDBC/PostgreSQL (MVP)

## Goal

Complete Task 8.1 of `agent/design-v2/11-opensearch-migration-plan.md` after the accepted OpenSearch deployment (`2ebd739`). Remove the legacy JDBC/Liquibase/PostgreSQL path from code, runtime and test infrastructure without data migration, dual write or weakening the OpenSearch contracts. One node/one primary shard/zero replicas; no heavy load or HA checks.

## Scope

1. Remove `tc-schema-changelog` and `tc-schema-migrator` from the reactor and delete those module directories. Remove corresponding dependency management, image properties, Docker build references and obsolete deployment helpers. Preserve `tc-opensearch-migrator`.
2. Remove JDBC adapters, SQL-specific repositories/partition maintenance, datasource/fallback/transaction configuration and JDBC-only error handling from production. Keep domain ports, row/DTOs and the OpenSearch implementations. Remove `QueryFallbackDataSourceConfiguration`, `ReplicaFirstDataSource` and remaining JDBC transaction/read infrastructure if still present; do not leave dormant DataSource beans.
3. Remove PostgreSQL, JDBC and Liquibase dependencies from `tc-persistence`, `tc-ingester`, `tc-query-api`, `tc-test-infra` and any other affected module. Keep only dependencies actually used by production/tests. Delete JDBC-specific tests rather than converting them into weak no-ops; preserve comprehensive OpenSearch contract/golden tests and testmodel builders shared by them.
4. Remove PostgreSQL Testcontainers, Liquibase migrations, JDBC probes/roles and service connections from `tc-test-infra`. Keep Kafka, WireMock, MutableClock and OpenSearch test-jar support. Ensure no `org.postgresql`, `javax.sql`, `DataSource`, `JdbcTemplate`, `NamedParameterJdbcTemplate`, Liquibase or PostgreSQL Testcontainers remains in production/runtime classpaths.
5. Update `opentelemetry-demo` E2E/test infrastructure to OpenSearch: business modules still emit traces only and need no database. Replace Testcontainers PostgreSQL/startup properties with OpenSearch provisioning/client properties and remove stale SQL assertions. Preserve the real three-service workflow and Collector E2E.
6. Remove obsolete Compose/services/volumes/scripts references. Existing external PostgreSQL volumes/backups must not be deleted or read. Do not edit `.env` secrets; remove only public example/docs references in the documentation phase if needed.
7. Keep all new production code documented in Russian and free of FQDN. Add/update architecture checks that prevent reintroduction of JDBC into production OpenSearch modules.

## Verification

- Run `mvn clean verify` for the full `tcs-v2` reactor and `opentelemetry-demo/mvnw verify`; no heavy load.
- Run `mvn dependency:tree` for all runtime modules and save evidence that PostgreSQL/JDBC/Liquibase/DataSource is absent from production/runtime classpaths. Test-only remnants, if any, must be explicitly justified; the goal is no such remnants.
- Run Python contract tests and a fresh functional `./start-demo.sh` from empty OpenSearch storage. Confirm healthy services and important-operation readiness.
- Check `git diff --check`; do not edit plan/STATE/README/design docs/KB in this code packet and do not commit.
- Write `agent/orchestration/reports/os-phase8-code.md`: DONE/BLOCKED, removed/retained paths, exact tests, dependency evidence and remaining documentation work.

Return DONE/BLOCKED, changed files, verification and blockers.
