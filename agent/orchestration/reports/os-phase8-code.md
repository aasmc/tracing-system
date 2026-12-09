# OS Phase 8.1 — удаление legacy JDBC/PostgreSQL

**Статус: DONE.** Task 8.1 выполнен по `agent/orchestration/briefs/os-phase8-code.md` после Phase7 `2ebd739`. Коммит не создавался. План/STATE/README/design docs/KB не изменялись. `.env` не изменялся. Старые PostgreSQL volumes не читались и не удалялись. Нагрузочные, HA и restore проверки не выполнялись.

## Удалено

- Модули `tcs-v2/tc-schema-changelog/` и `tcs-v2/tc-schema-migrator/` полностью, включая Liquibase changelogs, `SchemaMigratorApplication`, application config и SQL-specific tests. Из `tcs-v2/pom.xml` удалены module declarations, dependency management и `tc.image.postgres`.
- Все `Jdbc*.java` adapters в `tc-persistence`: analytics, settings, ordinary/important readers/writers, operation projection/work, attribute/search/summary, partition repository. `PartitionRepository.java` также удалён. Сохранены domain ports, rows/DTOs, routing adapters и OpenSearch implementations.
- Production transaction/datasource paths: `PartitionMaintainer`, `QueryTransactions`, `QueryFallbackDataSourceConfiguration`, `ReplicaFirstDataSource`, `@Transactional`, SQLSTATE handling и JDBC transaction synchronization. `QueryProperties.fallbackHealthCacheTtl` и SQL-specific `dropLockTimeout` удалены из production config и shortened profile.
- JDBC test infrastructure: `JdbcProbe`, `RoleSwitchingDataSource`, `TestRoles`, `LiquibaseMigrations`, `iac-bootstrap.sql`, PostgreSQL Testcontainers и service connections. `tc-test-infra` сохраняет Kafka/OpenSearch Testcontainers, WireMock, MutableClock и Kafka/JWT support.
- SQL-specific tests: все JDBC tests в `tc-persistence/src/test`, `PostgresOutageIT`, `PartitionMaintainerIT`, `ResourceWriteCacheIT`, `IngesterApplicationIT`, `OtlpRecordListenerIT`, `ReplicaFallbackIT`, `QueryApiApplicationIT`, `TcContainersIT`, rollback/role contract tests. `TestPartitions` удалён. Сохранён `testmodel/db/IngestBatchBuilder` для OpenSearch fixtures.
- `deploy/postgres/init-tcs.sh` как obsolete deployment helper. Сохранён `tc-opensearch-migrator` и существующий Compose `migrator` service.

## Сохранено и обновлено

- `tc-persistence` содержит только persistence ports, rows, routing adapters и testmodel builders. `spring-context` нужен для routing annotations; `spring-tx` оставлен только для data-access exception contracts (`QueryTimeoutException`, `DuplicateKeyException`), не для transaction manager/DataSource.
- `tc-test-infra` использует только Kafka/OpenSearch Testcontainers. `TcContainers` и `TcContainersConfiguration` больше не создают PostgreSQL или JDBC service connections.
- Ingester/query test fixtures используют только OpenSearch. `IngesterTestConfiguration` заменяет только DLQ; `QueryApiTestConfiguration` создаёт fixture writers и fault-injection clients.
- `IdpLoginE2EIT` запускает три business services, ingester и query-api с `tcs.opensearch.uris`/insecure test mode и без datasource/Liquibase properties. Реальный трёхтрейсовый workflow и Collector E2E сохранены.
- `OpenSearchDependencyArchitectureTest` запрещает `org.springframework.jdbc`, `org.postgresql` и `javax.sql` в production `tc-opensearch`. Существующий domain architecture check также запрещает JDBC.
- Новые/изменённые production comments документируют OpenSearch-only поведение по-русски, без FQDN.

## Проверки

### Полный TCS clean verify

`mvn -f tcs-v2/pom.xml clean verify` — **BUILD SUCCESS** за 16:56 min, **513 tests, 0 failures, 0 errors, 0 skipped**, все JaCoCo и Spotless checks зелёные. Evidence: `/tmp/tcs-os-phase8-verify/tcs-clean-verify.log`.

По модулю query-api: **126 tests**, все coverage checks passed. `tc-persistence` больше не содержит JDBC adapter tests; общие testmodel builders продолжают собираться в test-jar.

### OpenTelemetry demo

`opentelemetry-demo/mvnw -f opentelemetry-demo/pom.xml verify` — **BUILD SUCCESS**, **12 tests, 0 failures/errors/skipped**, включая полный IdP → Kafka → ingester → OpenSearch → Query API E2E. Evidence: `/tmp/tcs-os-phase8-verify/demo-verify.log`.

Перед этим были установлены текущие TCS artifacts через `mvn -f tcs-v2/pom.xml install -DskipTests -Djacoco.skip=true`; это подготовка локального `.m2`, а не замена полного clean verify.

### Dependency evidence

`mvn -f tcs-v2/pom.xml dependency:tree` — **BUILD SUCCESS**, вывод сохранён в `/tmp/tcs-os-phase8-verify/dependency-tree.log`.

По всему tree отсутствуют `org.postgresql`, PostgreSQL driver, `spring-jdbc`, `spring-boot-jdbc`, `javax.sql`, `DataSource`, `JdbcTemplate`, `NamedParameterJdbcTemplate`, Liquibase и PostgreSQL Testcontainers. Test-only remnants этих зависимостей также отсутствуют. `spring-tx` явно оправдан выше как data-access exception API, не JDBC runtime.

### Python contracts

- `python3 -B deploy/demo/verify/test_compose_contract.py` — **11/11 PASS**.
- `python3 -B deploy/demo/verify/test_a9_contract.py` — **4/4 PASS**.
- `python3 -B deploy/demo/verify/test_live_evidence.py` — **10/10 PASS**, включая bounded important-operation и indexed-key waits.

`git diff --check` — успешно. Shell syntax checks ранее принятого `check-acceptance.sh` остаются применимыми; SQL-specific deployment helpers больше не вызываются.

### Fresh functional start

`COMPOSE_PROJECT_NAME=tcs-os-phase8-fresh ./start-demo.sh` — **PASS** на новом пустом OpenSearch volume. Все 10 long-running services healthy, migrator/kafka-init/keycloak-init exit 0, demo settings созданы.

Important-operation readiness: operation `as-5b03e5d5-1290-407c-9de3-7bb9a6a4b9d5`, ровно 3 important traces, `partial=false`, matched rule `Demo: successful user-000`, ожидаемые services/linking. Counts: `all_operation_count=12`, `trace_count=822`, `important_total=198`, `important_errors=182`. Evidence: `/tmp/tcs-os-phase8-fresh/start-demo-retry.log`. Стек оставлен запущенным, generator работает.

## Изменённые paths

- `tcs-v2/pom.xml`, `tcs-v2/tc-persistence/pom.xml`, `tcs-v2/tc-test-infra/pom.xml`, `tcs-v2/tc-ingester/pom.xml`, `tcs-v2/tc-query-api/pom.xml`.
- Production: `IngesterApplication`, `IngesterProperties`, `IngestService`, `ImportantBackfill`, `OtlpRecordListener`, `OrdinaryIndexMaintainer`, `ResourceWriteCache`, `OpenSearchMigratorApplication`, `AnalyticsService`, `BusinessOperationServiceImpl`, `ImportantOperationService`, `ImportantTraceService`, `OpenSearchQueryExceptionHandler`, `QueryApiApplication`, `QueryProperties`, `TraceAssemblerImpl`, оба application.yaml.
- Test infrastructure: `TcContainers`, `TcContainersConfiguration`, `InfraTestApplication`, `IngesterIT`, `IngesterTestConfiguration`, `QueryApiIT`, `QueryApiTestConfiguration`, `OpenSearchClientConfigurationIT`, `OpenSearchDependencyArchitectureTest`, `OpenSearchStarterIT`, `testmodel/db/package-info.java`, `test/resources/application-it.yaml`.
- OpenSearch tests обновлены в `tc-ingester`: `ImportantBackfillIT`, `ImportantBackfillPagingIT`, `ImportantRetentionIT`, `ImportantTraceIngestIT`, `IngestServiceIT`, `IngesterPropertiesBindingTest`, `MessagingITSupport`, `MissingPartitionIT`, `ReplayIT`, `SelfTracingIT`, `StartupIT`.
- OpenSearch tests обновлены в `tc-query-api`: `AnalyticsControllerIT`, `AnalyticsTimeoutIT`, `AttributeKeysControllerIT`, `AttributeSearchIT`, `BusinessOperationControllerIT`, `BusinessOperationImportanceIT`, `BusinessOperationServiceIT`, `IdpLoginFixture`, `ImportantOperationControllerIT`, `ImportantTraceControllerIT`, `OpenSearchSnapshotIT`, `OperationProjectorIT`, `ProblemDetailIT`, `QuerySnapshotIT`, `QueryTimeoutIT`, `RestWiringSmokeIT`, `SearchControllerIT`, `SettingsControllerIT`, `SettingsServicesIT`, `SpanControllerIT`, `StorageContractIT`, `TraceAssemblerIT`, `TraceControllerIT`.
- Demo: `opentelemetry-demo/idp-service/src/test/java/ru/aasmc/opentelemetrydemo/idp/IdpLoginE2EIT.java`, `opentelemetry-demo/idp-service/src/test/resources/application.properties`.
- Retention profile/evidence: `deploy/demo/retention/docker-compose.retention.yml`, `deploy/demo/retention/retention_drill.py`.
- Этот отчёт: `agent/orchestration/reports/os-phase8-code.md`.

Удалённые paths перечислены в первом разделе. Остальные paths не менялись.

## Оставшаяся документационная работа

Root `README.md`, `opentelemetry-demo/README.md`, design docs и KB содержат исторические PostgreSQL references. Они намеренно не редактировались в этом code packet по ограничению задачи. Их обновление относится к documentation phase, а не к оставшемуся runtime JDBC. Runtime/production/test classpaths больше не содержат JDBC/PostgreSQL.
