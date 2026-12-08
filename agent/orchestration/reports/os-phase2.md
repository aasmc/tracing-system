# OS Phase 2 — DONE

Tasks 2.1–2.3 реализованы в MVP: ordinary span/attribute/resource documents и retention работают в OpenSearch.
Один узел, `number_of_shards=1`, `number_of_replicas=0`, `wait_for_active_shards=1`; ordinary path не использует refresh.

## Реализация

- Codec сохраняет все persistence rows, arbitrary JSON types, unsigned fixed-width IDs и точный `end_time`.
  Natural IDs детерминированы; attribute ID — SHA-256 (64 байта). Canonical `content_hash` рекурсивно сортирует
  объектные ключи, сохраняет массивы и исключает technical metadata.
- ResourceRow разворачивается во все buckets со спанами того же resourceHash, дедуплицируется по bucket/hash и
  получает bucket-local seen_at. ResourceWriteCache также ключуется по bucket/hash: новый bucket не подавляется
  свежестью другого, повтор не создаёт документов, старые bucket-записи вытесняются по retention window.
- При mixed fresh/stale writer добавляет в write list только точные stale bucket/resourceHash пары: fresh пары
  отбрасываются до ResourceRow/content hash, не меняют seen_at/content_hash и не вызывают 409 при replay. Cache
  после записи обновляется тоже только для stale пар.
- Bulk writer группирует concrete receivedAt buckets и сохраняет resources→spans→attributes, routing и bounded
  action/byte splits. Проверяются HTTP, top-level errors, каждый item/status и shard result. Duplicate 409 принимается
  только после realtime GET с тем же routing и совпадающим content hash; конфликт останавливает пакет.
- Retriable 429/503/timeout получают bounded exponential backoff+jitter. Mapping/content errors non-retriable,
  missing concrete bucket классифицируется как expired и не пересоздаётся writer. Метрики/логи не содержат payload.
- Ordinary write завершается до существующего JDBC work request; important processing выполняется после него.
  Распределённой транзакции нет: Kafka `AckMode.BATCH` подтверждает offsets только после полного успеха, а replay
  восстанавливает частичные sub-bulks через deterministic create. JDBC contracts и dual write production не менялись.
- Retention обеспечивает current/future buckets и read aliases, сначала удаляет expired buckets из aliases, затем
  concrete indices. Permanent/important indices не перечисляются и не удаляются. `tcs.partitions.ahead/dropped`
  сохранены, добавлены backend/family tags.
- `ordinary-retention` lease использует owner, expiry, монотонный fencing token и CAS по seq_no/primary_term.
  Realtime owner/token/expiry проверяется перед каждым destructive delete; потерянный token останавливает удаление.
- OpenSearch test support перенесён в test-jar `tc-opensearch`, устранён Maven cycle. Initializer подключается явно,
  а не глобальным spring.factories. Migrator явно исключает DataSource auto-configuration. Inline FQDN в новых
  writer/repository/scheduler tests заменены обычными imports.

## Изменённые файлы

- Build: `tcs-v2/pom.xml`, `tcs-v2/tc-opensearch/pom.xml`, `tcs-v2/tc-ingester/pom.xml`,
  `tcs-v2/tc-query-api/pom.xml`, `tcs-v2/tc-test-infra/pom.xml`.
- Codec: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/codec/DocumentIds.java`,
  `SpanDocument.java`, `AttributeDocument.java`, `ResourceDocument.java`, `OpenSearchDocumentMapper.java`.
- Writer: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/write/OpenSearchBulkExecutor.java`,
  `OpenSearchSpanBatchWriter.java`, `BulkFailure.java`; порт `tc-persistence/.../SpanBatchWriter.java`.
- Retention: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/schema/OpenSearchIndexRepository.java`,
  `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/partition/OpenSearchIndexMaintainer.java`,
  `OrdinaryIndexMaintainer.java`, `PartitionMaintainer.java`, `PartitionMaintenanceScheduler.java`,
  `StartupPartitionMaintenance.java`.
- Ingester: `IngesterApplication.java`, `IngesterConfiguration.java`, `IngestService.java`,
  `write/ResourceWriteCache.java`, `kafka/IngesterKafkaConfiguration.java`, `kafka/OtlpRecordListener.java`
  в соответствующих main-пакетах.
- Migrator: `tcs-v2/tc-opensearch-migrator/src/main/java/ru/aasmc/tracing/collector/opensearch/migrator/OpenSearchMigratorApplication.java`.
- Test support moved to `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/testinfra/`:
  `OpenSearchProbe.java`, `OpenSearchTestContextInitializer.java`, `OpenSearchContainersIT.java`,
  `it/OpenSearchTestApplication.java`; старые файлы в `tc-test-infra` и его `META-INF/spring.factories` удалены,
  `tc-test-infra/.../it/InfraTestApplication.java` больше не импортирует OpenSearch client.
- New tests: `codec/OpenSearchDocumentMapperIT.java`, `write/OpenSearchSpanBatchWriterIT.java`,
  `schema/OpenSearchIndexRepositoryIT.java` в `tc-opensearch`; `OpenSearchIndexMaintainerIT.java`,
  `OpenSearchWriteFailureIT.java` и `OpenSearchResourceFanOutIT.java` в `tc-ingester`.
- Updated tests: `tc-ingester/.../IngesterIT.java`, `IngesterTestConfiguration.java`, `ResourceWriteCacheIT.java`, `SchedulerIT.java`,
  `PartitionMaintainerIT.java`, `PostgresOutageIT.java`; `tc-query-api/.../QueryApiIT.java`;
  `tc-opensearch/.../OpenSearchClientConfigurationIT.java` и `spike/OpenSearchStarterIT.java`.

## Red/green evidence

- `OpenSearchDocumentMapperIT`: 5/5 — round-trip, Encodings semantics, negative IDs, equal microsecond starts,
  deterministic IDs и canonical hash. Начальные lexical UUID/JSON/millis assertions исправлены без ослабления mapper.
- `OpenSearchSpanBatchWriterIT`: 9/9 — replay, partial sub-bulk+full replay, real mapping 400, 429/503, timeout,
  acknowledge loss, conflicting 409 и expired bucket. Bulk errors flag корректно учитывает принятые duplicate items.
- `OpenSearchIndexRepositoryIT`: 2/2 — future coverage/aliases, монотонный CAS token и запрет delete старого owner.
- `OpenSearchIndexMaintainerIT`: 4/4 — future coverage, exact drop boundary, permanent preservation, частичное и
  повторное удаление, foreign lease. Expired и retained span documents доказывают shortened retention на данных.
- `OpenSearchResourceFanOutIT`: 2/2 — split trace в двух receivedAt buckets создаёт ровно один resource document
  в каждом с корректным seen_at; replay после заполнения cache не создаёт дублей и лишних документов. Regression
  fresh+new bucket с двумя resourceHash доказывает неизменность fresh seen_at/content_hash, bucket-local seen_at
  новых документов, freshness всех записанных пар и успешный повтор без 409.
- Focused writer/fan-out/cache: **16 tests, 0 failures, 0 errors, 0 skipped**, BUILD SUCCESS за 45 с.
- `ResourceWriteCacheIT`: 5/5 — freshness по bucket/hash, новый bucket обязателен к записи, replay свеж,
  rollback и независимое TTL eviction сохраняют bounded semantics.
- `OpenSearchWriteFailureIT`: 1/1 — при конфликтующем втором Kafka record committed offset остаётся на первом
  при nonzero end offset; после удаления конфликта replay завершается. Используется уникальный топик без collision.
- `SchedulerIT`: 1/1 — настоящий тик создаёт/удаляет buckets трёх families. Migrator lifecycle: 2/2 без DataSource.
- Composite JDBC+OpenSearch maintainer существует только в старых test fixtures: ImportantBackfill 5/5,
  MissingPartition 1/1, PostgresOutage 1/1. Это не production dual write.

## Полные проверки

- `mvn verify -pl tc-ingester,tc-opensearch -am`: **BUILD SUCCESS**, 3:49;
  **423 tests, 0 failures, 0 errors, 0 skipped** по текущему запуску.
- `mvn clean verify -pl tc-test-infra,tc-opensearch-migrator,tc-opensearch,tc-ingester,tc-query-api -am`:
  **BUILD SUCCESS**, 4:49; **550 tests, 0 failures, 0 errors, 0 skipped** по XML после clean.
  По модулям: domain 173, test-infra 12, persistence 62, opensearch 50, starter 38,
  opensearch-migrator 2, ingester 88, query-api 125.
- Spotless check проходит во всех reactor modules; `git diff --check` чист.
- Dependency tree: `opensearch-java:3.11.0`, Jackson 3 core/databind `3.3.0`,
  Jackson 2 core/databind `2.21.8`; `jackson-annotations:2.23` транзитивно из Jackson 3.

## Отклонения и следующая работа

- Нагрузочные/HA/Compose/demo запуски, dual write, sharding и PostgreSQL data migration не выполнялись.
- Read/query, important, settings и operation projection остаются на прежних adapters до своих фаз;
  operation work остаётся JDBC и вызывается после ordinary OpenSearch успеха. Cross-store atomicity не заявляется.
- План, STATE, README и база знаний не изменялись; commit не выполнялся.
