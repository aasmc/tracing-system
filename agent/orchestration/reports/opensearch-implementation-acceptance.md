# OpenSearch Phase 7 implementation acceptance

**Статус: DONE.** Tasks 7.1–7.2 выполнены в MVP scope: новый single-node OpenSearch 3.10.1, migrator, новые пустые indices, OpenSearch-only runtime, Compose/start-demo, live/API/UI, analytics, ordinary/important retention. Коммит не создавался. План/STATE/README/KB не изменялись. Посторонние untracked `agent/design-v2/12-data-prepper-hybrid-plan.md` и `agent/orchestration/briefs/os-phase7.md` не изменялись.

Старые PostgreSQL volumes не читались, не мигрировались и не удалялись. Все `down -v` выполнялись только для новых изолированных Compose projects. Финальный interactive project `tcs-os-final-interactive` оставлен запущенным и healthy; load generator также запущен.

## Что реализовано

- `docker-compose.yml` использует `opensearchproject/opensearch:3.10.1`, один `opensearch-data` volume, healthcheck и resource limits. `migrator` собирает `tc-opensearch-migrator` и успешно завершается перед ingester/query. Повторный provisioning также проверен.
- `deploy/opensearch/opensearch.yml` задаёт single-node discovery. Security plugin отключён только для изолированного demo без публикации порта. `deploy/opensearch/security/roles.yml` — только документированный future least-privilege пример, не production TLS/RBAC.
- Ingester/query стартуют без PostgreSQL и без `SPRING_DATASOURCE_*`: `DataSourceAutoConfiguration` исключён. `ImportantTraceMaintenance` использует `OpenSearchLeaseRepository` с fencing, а `QueryTransactions` выполняет работу в OpenSearch PIT sessions без JDBC transaction/statement timeout. Legacy replica fallback не регистрируется production component scan и подключается только в своём JDBC contract test.
- Writer, migrator, ordinary maintenance и realtime resource reads используют согласованную bucket width: 10m по умолчанию и 1m в shortened retention profile. Demo provisioning использует `refresh_interval=100ms`; default остаётся `1s` с каноническим представлением (не `1000ms`).
- Demo consumer получает `fetch.min.bytes=1`, чтобы существующий small load не задерживался inherited 1 MiB fetch threshold. `ResourceWriteCache` больше не требует JDBC transaction после успешной OpenSearch записи; legacy transaction fixtures сохраняют deferred commit/rollback semantics. Projection lease — 5 минут на bounded batch.
- `deploy/docker/demo-jvm.Dockerfile` использует Maven cache `sharing=locked` и удаляет только локальный generated metadata перед install, устраняя гонку параллельных business image builds.
- Все live/analytics/retention probes используют OpenSearch count/search/index/scroll APIs, не SQL. PostgreSQL pause заменён на OpenSearch pause/unpause. `deploy/opensearch/verify/check-acceptance.sh` содержит только bounded functional checks; benchmark и snapshot-restore шаги отсутствуют.

## Мерцание important operations и новая readiness-гарантия

Подтверждённая причина: important registry/copies появляются раньше operation projection и important flags. Поэтому `/important` мог показать records, пока `operationsOf` для свежего trace ещё возвращал `[]`; одной проверки `important-traces/stats > 0` было недостаточно.

`deploy/demo/verify/verifier.py` теперь создаёт deterministic `user-000/bookstore-web/success` workflow и вызывает bounded `wait_important_operation(session_id, timeout=120, expected_traces=3)`. Ожидание требует одновременно:

- detail operation и `/api/v2/important-operations` видят один и тот же primary session;
- ровно 3 traces, `important=true`, `partial=false`, `availableTraceCount=3`, отсутствие errors/truncation;
- `expiresAt` и непустые `matchedRules` с `ruleId/ruleName` у каждого summary;
- ожидаемые services и roots, session linking у T1/T2 и отсутствие прямого session link у T3.

Readiness возвращает `important_session_id`, `important_operation_count=1` и полное operation evidence. `wait_indexed_keys` также ждёт публикацию attribute keys с bounded timeout, поскольку key cache отстаёт от projection. Общий deadline `start-demo.sh` — 10 минут; отдельные waits остаются ограниченными 60/120 секунд. Production eventual semantics не изменялись, нагрузка не увеличивалась.

Итоговое readiness evidence: operation `as-ec03f23a-526f-4e23-9c1b-858d733d698e`, 3 important traces, `partial=false`, matched rule `Demo: successful user-000`, expected services. `important_total=377`, `important_errors=333`, `all_operation_count=399`, `trace_count=2142`.

## Проверки и точные результаты

### Build/static/unit

- `mvn -f tcs-v2/pom.xml verify` — **BUILD SUCCESS**, 18:40 min; **647 tests, 0 failures, 0 errors, 0 skipped**. Все JaCoCo и Spotless checks passed. Log: `/tmp/tcs-os-mvp-verify-final3/mvn-verify.log`.
- `mvn -f tcs-v2/pom.xml -pl tc-opensearch -am -Dtest=OpenSearchOperationProjectionRepositoryIT,OpenSearchOperationWorkRequestRepositoryIT -Dsurefire.failIfNoSpecifiedTests=false test` — **7/7 PASS**. Log: `/tmp/tcs-os-mvp-targeted-refresh-revert.log`.
- `mvn -f tcs-v2/pom.xml -pl tc-opensearch -am -Dtest=OpenSearchSchemaProvisionerIT -Dsurefire.failIfNoSpecifiedTests=false test` — **8/8 PASS**. Log: `/tmp/tcs-os-mvp-provisioner-test.log`.
- `npm --prefix tcs-v2/tc-ui ci` — успешно; npm сообщил 38 existing dependency vulnerabilities (21 moderate, 15 high, 2 critical); audit fix не выполнялся.
- `npm --prefix tcs-v2/tc-ui test` — **11 files, 71 tests passed**. `/tmp/tcs-os-mvp-ui/unit.log`.
- `npm --prefix tcs-v2/tc-ui run typecheck` — успешно. `/tmp/tcs-os-mvp-ui/typecheck.log`.
- `npm --prefix tcs-v2/tc-ui run build` — успешно, 119 modules. `/tmp/tcs-os-mvp-ui/build.log`.
- `python3 -B deploy/demo/verify/test_compose_contract.py` — **11/11 PASS**.
- `python3 -B deploy/demo/verify/test_a9_contract.py` — **4/4 PASS**.
- `python3 -B deploy/demo/verify/test_live_evidence.py` — **10/10 PASS**, включая bounded important-operation и indexed-key waits.
- `bash -n start-demo.sh deploy/opensearch/verify/check-acceptance.sh deploy/demo/verify/run-live.sh deploy/demo/analytics/run-analytics.sh deploy/demo/retention/run-retention.sh deploy/demo/retention/run-important-retention.sh` — успешно.
- `docker compose ... config --quiet` для base и retention profiles — успешно; `git diff --check` — успешно. `tc-opensearch/pom.xml` не содержит Spring JDBC/PostgreSQL dependencies; demo production scripts не содержат `psql`/SQL assertions.

### Live and functional

- `COMPOSE_PROJECT_NAME=tcs-os-final-interactive ./start-demo.sh` — **PASS** на новых indices; migrator exit 0, все long-running services healthy, settings созданы, analytics/important nonzero, important operation собрана. Evidence: `/tmp/tcs-os-mvp-final-interactive/`.
- `deploy/demo/verify/run-live.sh /tmp/tcs-os-mvp-live6` — **PASS L-08…L-12**:
  - real workflow, direct traces/operation, AND search, Keycloak and Chromium journey passed;
  - DLQ key/value/reason/source metadata и metric passed;
  - OpenSearch pause дал lag 4, operation была unavailable; после unpause recovery дал ровно 13 spans и 13 distinct identities, lag 0;
  - bounded existing functional load 303.996 s, lag max 19/final 0; 225490 textual values scanned, 0 secret-like attribute rows, 0 malformed code hashes; `benchmark=false`;
  - source provenance equivalent, evidence SHA-256 `33b2a878d0e2d5db3a41b65058498e086ac11a7a5b4aa1b2e76336e44f91b31b`.
- `deploy/demo/analytics/run-analytics.sh /tmp/tcs-os-mvp-analytics` — **PASS**: settings idempotent, exact API/OpenSearch counts совпали (`17` operations, `287` traces, `54` bookstore traces), success/error important filters passed. Все 3 `analytics-journey.spec.ts` tests passed, включая important waterfall/timeline, errorsOnly, admin windows/widget и demo mutation forbidden. Cleanup: 0 containers/volumes/networks.
- `deploy/demo/retention/run-retention.sh /tmp/tcs-os-mvp-ordinary-retention2` — **PASS**: initial 13 spans, 47 unique natural attribute identities, 6 session links; после drop все 0. Expected drop `2026-12-08T21:25:05Z`, detected `21:25:12.058673Z`; span/attribute counters increased, lag 0, no lock/partition errors. Cleanup: 0 containers/volumes/networks.
- `deploy/demo/retention/run-important-retention.sh /tmp/tcs-os-mvp-important-retention3` — **PASS**: ordinary trace стал 404; important trace остался 200, operation стал `partial` с одним important member; после important expiry trace стал 404, registry/spans/attributes/resources удалены. Chromium подтвердил survived и expired states. Cleanup: 0 containers/volumes/networks.
- Финальный `verifier workflow` после остановки generator на время догона projection — **PASS**: session `as-ebcb3f28-41e5-4267-be50-d3c95ac607a9`, 3 traces, auth/CORS checks passed. Generator перезапущен; `/tmp/tcs-os-mvp-final-interactive/workflow-stopped-load.log`.

`check-acceptance.sh` прошёл shell syntax check; его шаги выполнялись отдельно с результатами выше. Единый wrapper повторно не запускался, чтобы не дублировать уже успешный полный acceptance.

## Оставшиеся JDBC paths

Production runtime не требует DataSource/PostgreSQL. Остаются только legacy/тестовые paths для Phase 8:

- `tc-persistence` JDBC adapters и legacy `tc-schema-changelog`/`tc-schema-migrator` modules;
- `PartitionMaintainer`, `QueryFallbackDataSourceConfiguration`, `ReplicaFirstDataSource` — не зарегистрированы в production;
- JDBC fixtures и `ReplicaFallbackIT`/`IngesterTestConfiguration` создают DataSource явно только для старых contract tests;
- `OtlpRecordListener` сохраняет legacy SQLException handling, но не создаёт JDBC infrastructure.

## Изменённые файлы

- `docker-compose.yml`, `start-demo.sh`, `deploy/docker/demo-jvm.Dockerfile`;
- `deploy/opensearch/opensearch.yml`, `deploy/opensearch/security/roles.yml`, `deploy/opensearch/verify/check-acceptance.sh`;
- `deploy/demo/analytics/analytics_demo.py`, `deploy/demo/analytics/run-analytics.sh`;
- `deploy/demo/retention/docker-compose.retention.yml`, `deploy/demo/retention/retention_drill.py`, `deploy/demo/retention/important_retention.py`, `deploy/demo/retention/run-retention.sh`, `deploy/demo/retention/run-important-retention.sh`;
- `deploy/demo/verify/live_smoke.py`, `deploy/demo/verify/run-live.sh`, `deploy/demo/verify/verifier.py`, `deploy/demo/verify/test_a9_contract.py`, `deploy/demo/verify/test_compose_contract.py`, `deploy/demo/verify/test_live_evidence.py`;
- `opentelemetry-demo/ui-e2e/journey.spec.ts`;
- `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/IngesterApplication.java`;
- `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/IngesterConfiguration.java`;
- `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/important/ImportantBackfill.java`;
- `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/important/ImportantTraceMaintenance.java`;
- `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/kafka/OtlpRecordListener.java`;
- `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/partition/OpenSearchIndexMaintainer.java`;
- `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/write/ResourceWriteCache.java`;
- `tcs-v2/tc-ingester/src/test/java/ru/aasmc/tracing/collector/ingest/IngesterTestConfiguration.java`;
- `tcs-v2/tc-ingester/src/test/java/ru/aasmc/tracing/collector/ingest/ResourceWriteCacheIT.java`;
- `tcs-v2/tc-opensearch-migrator/src/main/java/ru/aasmc/tracing/collector/opensearch/migrator/OpenSearchMigratorApplication.java`;
- `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchQueries.java`;
- `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchTraceReader.java`;
- `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/schema/IndexNames.java`;
- `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/schema/OpenSearchIndexRepository.java`;
- `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/schema/OpenSearchSchemaProvisioner.java`;
- `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/write/OpenSearchSpanBatchWriter.java`;
- `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/schema/IndexNamesTest.java`;
- `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/OpenSearchAdaptersConfiguration.java`;
- `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/OpenSearchQueryExceptionHandler.java`;
- `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/QueryApiApplication.java`;
- `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/QueryFallbackDataSourceConfiguration.java`;
- `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/QueryProperties.java`;
- `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/QueryTransactions.java`;
- `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/RetentionSettings.java`;
- `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/QuerySnapshotIT.java`;
- `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/ReplicaFallbackIT.java`;
- `agent/orchestration/reports/opensearch-implementation-acceptance.md` (этот отчёт).

`deploy/demo/analytics/docker-compose.analytics.yml` и `deploy/demo/retention/docker-compose.important-retention.yml` не потребовали изменений: это port/security overrides без JDBC dependencies.

## Отложено и не заявлено как пройденное

- Multi-node/HA, node-loss, sharding и production sizing;
- Heavy load, profile-M и performance benchmarks;
- Snapshot/restore drills.

Эти сценарии не выполнялись; restore-drill script не создавался.
