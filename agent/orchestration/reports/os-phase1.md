# OS Phase 1 — DONE

Tasks 1.1–1.3 реализованы в MVP-объёме: один OpenSearch 3.10.1, один shard, ноль replicas.
Production backend adapters, backend switch, dual write, JDBC data migration и нагрузочные/HA проверки не добавлялись.

## Реализация

- Явный `ApacheHttpClient5Transport`, Jackson 3 BOM 3.3.0, bounded pool, timeouts, credentials, trustStore,
  hostname verification, insecure HTTP только для тестов, closeable lifecycle и health indicator.
- `tc-ingester` и `tc-query-api` явно импортируют client configuration; JDBC-адаптеры не изменены. Без явного
  `tcs.opensearch.uris` client/transport/health не создаются, поэтому JDBC deployment стартует без OpenSearch.
- JVM-singleton Testcontainers с 512 MiB heap, direct `OpenSearchTestContextInitializer`, CRUD/PIT/tasks probe.
  Reset принимает конкретный fixture owner prefix; schema/migrator/probe owners разделены, global wildcard удалён.
- UTC 10-minute buckets, 12 versioned templates, 9 permanent indices, current+future buckets и
  атомарная синхронизация read aliases. Несовместимые templates/mappings/settings отклоняются.
  Important registry содержит `deletion_fencing_token:long`, `state`, `deleting_since` и `expires_at`.
- Boot migrator вызывает provisioning в main после создания context и закрывает context/transport через
  try-with-resources и при успехе, и при исходном исключении. Stored scripts-заглушки не создавались.
- Documentation-only проход покрыл русским Javadoc все новые production classes, public/package-visible API,
  record components и неочевидные private algorithms. `schema/package-info.java` фиксирует границы пакета,
  отличие time buckets от sharding и Phase 1 current/next buckets перед retention maintenance в Phase 2.

## Изменённые файлы

- Build/entry points: `tcs-v2/pom.xml`, `tcs-v2/tc-opensearch/pom.xml`,
  `tcs-v2/tc-opensearch-migrator/pom.xml`, `tcs-v2/tc-test-infra/pom.xml`,
  `tcs-v2/tc-ingester/pom.xml`, `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/IngesterApplication.java`,
  `tcs-v2/tc-query-api/pom.xml`, `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/QueryApiApplication.java`.
- Client: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/OpenSearchProperties.java`,
  `.../OpenSearchClientConfiguration.java`.
- Test infrastructure: `tcs-v2/tc-test-infra/src/main/java/ru/aasmc/tracing/testinfra/TcContainers.java`,
  `.../TcContainersConfiguration.java`, `.../OpenSearchProbe.java`, `.../OpenSearchTestContextInitializer.java`,
  `tcs-v2/tc-test-infra/src/main/resources/META-INF/spring.factories`,
  `tcs-v2/tc-test-infra/src/test/java/ru/aasmc/tracing/testinfra/it/InfraTestApplication.java`,
  `.../OpenSearchContainersIT.java`.
- Schema: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/schema/IndexNames.java`,
  `.../OpenSearchSchemaProvisioner.java`, `.../package-info.java`.
- Templates в `tcs-v2/tc-opensearch/src/main/resources/opensearch/templates/`:
  `span-v1.json`, `attribute-v1.json`, `resource-v1.json`, `important-span-v1.json`,
  `important-attribute-v1.json`, `important-resource-v1.json`, `important-registry-v1.json`,
  `settings-v1.json`, `operation-v1.json`, `operation-work-v1.json`,
  `operation-checkpoint-v1.json`, `lease-v1.json`.
- Migrator: `tcs-v2/tc-opensearch-migrator/src/main/java/ru/aasmc/tracing/collector/opensearch/migrator/OpenSearchMigratorApplication.java`,
  `.../OpenSearchMigratorProperties.java`, `tcs-v2/tc-opensearch-migrator/src/main/resources/application.yaml`,
  `tcs-v2/tc-opensearch-migrator/src/test/java/ru/aasmc/tracing/collector/opensearch/migrator/OpenSearchMigratorApplicationIT.java`.
- Tests: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/OpenSearchClientConfigurationIT.java`,
  `.../OpenSearchClientConfigurationTest.java`, `.../schema/IndexNamesTest.java`,
  `.../schema/OpenSearchSchemaProvisionerIT.java`;
  в существующем `.../spike/OpenSearchCompatibilityIT.java` открыты fixture class/methods для schema IT.

## TDD и focused evidence

- `IndexNamesTest`: красный запуск из-за отсутствующего `IndexNames`; затем 8/8 green, включая границы,
  pre-epoch, UTC/DST-independent round-trip и invalid names.
- `OpenSearchClientConfigurationIT`: красные запуски выявили отсутствие properties registration,
  ошибки insecure credentials, runtime Reactor dependencies и встроенную hostname verification;
  исправления подтверждены 2/2 green на реальном узле и self-signed TLS.
- `OpenSearchSchemaProvisionerIT`: красные запуски выявили server-normalized `_source`/template settings;
  семантическая совместимость без ослабления конфликтов подтверждена 8/8 green, включая fencing mapping.
- `OpenSearchClientConfigurationTest`: сначала воспроизведён startup failure без URI, затем 2/2 green без
  OpenSearch server; явный URI без credentials по-прежнему отклоняется.
- `OpenSearchContainersIT`: 3/3 green; два одновременно созданных owners доказали сохранность чужих
  indices/templates/aliases при параллельном reset, wildcard prefix отклоняется.
- `OpenSearchMigratorApplicationIT`: 2/2 green. Два отдельных запуска job дали идентичные snapshots:
  12 templates, 15 indices, 3 read aliases; failure test подтвердил исходное исключение, закрытый context
  и `Connection pool shut down` при повторном обращении к transport.

## Полные проверки

- После independent review `mvn verify -pl tc-test-infra,tc-opensearch-migrator,tc-opensearch,tc-ingester,tc-query-api -am`:
  **BUILD SUCCESS**, 3:56. По XML этого запуска: **526 tests, 0 failures, 0 errors, 0 skipped**.
  Включая JDBC и Phase 0: Compatibility 9, CompositeCursor 1, Starter 1.
- `mvn verify -pl tc-test-infra -am`: **BUILD SUCCESS**, 1:11;
  **42 tests, 0 failures, 0 errors, 0 skipped** (`tc-opensearch` 28 + `tc-test-infra` 14).
- Documentation-only проверка `mvn verify -pl tc-opensearch-migrator,tc-test-infra -am`:
  **BUILD SUCCESS**, 1:27, **43 tests, 0 failures, 0 errors, 0 skipped**.
- `mvn -pl .,tc-opensearch,tc-opensearch-migrator,tc-test-infra,tc-ingester,tc-query-api spotless:apply`
  и последующие `spotless:check`: success. `git diff --check`: clean.
- Dependency trees всех consumers (`tc-opensearch`, `tc-test-infra`, `tc-ingester`, `tc-query-api`):
  `opensearch-java:3.11.0`, Jackson 3 core/databind `3.3.0`, централизованный `tools.jackson:jackson-bom:3.3.0`.
  Baseline client runtime Jackson 2 core/databind `2.21.8` сохранён; production imports остаются Jackson 3.
  `reactive-streams:1.0.4`, `reactor-core:3.8.9`. Указанные inline FQDN заменены обычными imports.

## Отклонения и следующая работа

- Для MVP выбраны current+next bucket, `refresh_interval=1s`, `best_compression`,
  `translog.durability=request`, `wait_for_active_shards=1` при создании index.
- Spring Data starter сохранён только в test scope принятого Phase 0 spike; production starter/repositories нет.
- Кодеки и OpenSearch-адаптеры портов, retention/maintenance, CAS/work/projector и backend switch остаются
  работой следующих фаз. План, STATE, README и база знаний не изменялись; commit не выполнялся.
