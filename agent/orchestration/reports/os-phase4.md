# OS Phase 4 — DONE

Tasks 4.1–4.3 реализованы: important registry/copies/readers/search, live ordinary backfill и DELETING cleanup
полностью в OpenSearch. Important operations и golden REST сохранены. Один node, 1 primary shard, 0 replicas.

## Реализация

- `ImportantRegistryDocument` и `ImportantOpenSearchStore` хранят LIVE/DELETING, nested rule snapshots и CAS
  `_seq_no/_primary_term`. Merge сохраняет min firstReceivedAt, max lastReceivedAt и OR hasErrors; expiry меняется
  только для новых `(traceId,ruleId)`, replay и изменение retention старое совпадение не продлевают.
- `OpenSearchImportantTraceWriter` пишет deterministic children до registry, объединяет текущий batch с прежними
  ordinary documents, отклоняет DELETING и выполняет bounded ASC intersection для backfill. Production ingest
  получает полный исходный batch: fresh resource cache не должен скрывать resource от important copy.
- `OrdinaryImportantBatchLoader` читает spans/attributes/resources в одной PIT на всех ordinary aliases.
  `_index` family filters и `unmapped_type=keyword` сохраняют mapping/sort контракты; mutation между family reads
  не попадает в snapshot.
- Reader/summary/links/search требуют live registry (`expiresAt > now`, не DELETING). Search поддерживает
  registry+attribute intersection, rule/errors/time filters и exact stats. `Routing*` переключатели используют
  интерфейсы с qualifiers, shared JDBC contract остаётся рабочим.
- Cleanup делает CAS в DELETING с fencing token, проверяет token перед каждым destructive шагом и повторно перед
  registry DELETE. Children удаляются attributes → spans → resources → registry через synchronous
  `delete_by_query(conflicts=abort)`. Regression-тест доказывает, что воссозданный LIVE прежний cleanup не удалит.
- Backfill читает только live ordinary documents страницами, не продлевает существующие matches идемпотентно.
  `OpenSearchIndexMaintainer.ensureNow()` сразу reconciles read aliases для неистёкших buckets.
- Test-only `OpenSearchImportantFixtureWriter` удалён; query fixtures используют production writer. Important
  fixtures пересоздают только тестовые indices и ждут committed offsets, production dual write отсутствует.
- `tc-opensearch` не содержит `org.springframework.jdbc`/`JdbcAnalyticsRepository`; ArchUnit guard запрещает их
  возврат. Trace analytics использует OpenSearch и общий PIT. Operation projection остаётся JDBC до Phase6.
- `DelegatingAnalyticsRepository` + `OpenSearchOperationCriteria` разрешают operation criteria страницами
  OpenSearch attributes, а scalar/membership считают JDBC projection. Criteria, membership и group values
  используют service-owned PIT от `AnalyticsService`, поэтому запись между ними не меняет response snapshot.
  Пустые scalar criteria используют прежний JDBC SQL; dual write не выполняется.
- Ordinary resources допускают существующий document при новом `seen_at` без overwrite; spans/attributes и
  important children по-прежнему отклоняют другой content hash. `AttributeViews` сохраняет прежний JSON key order.

## Изменённые файлы

- `tc-opensearch/src/main/java/.../important/`: `ImportantDocuments`, `ImportantOpenSearchStore`,
  `ImportantRegistryDocument`, `OrdinaryImportantBatchLoader`, `OpenSearchImportantTraceWriter`,
  `OpenSearchImportantTraceMetadataRepository`, `OpenSearchImportantTraceReader`,
  `OpenSearchImportantTraceSummaryRepository`, `OpenSearchImportantTraceAttributeLinks`,
  `OpenSearchImportantTraceSearchRepository`, `OpenSearchImportantTraceMaintenanceRepository`.
- `tc-opensearch/src/main/java/.../codec/`: `AttributeDocument`, `DocumentIds`.
- `tc-opensearch/src/main/java/.../query/`: `IntersectingTraceIdStream`, `OpenSearchAnalyticsRepository`,
  `OpenSearchQueries`, `OpenSearchRequeueOperationWorkRequestRepository`, `OpenSearchTraceAttributeLinks`,
  `OpenSearchTraceSummaryRepository`, `TraceIdCursorStream`, `OpenSearchTraceIdStreams`.
- `tc-opensearch/src/main/java/.../write/`: `OpenSearchBulkExecutor`, `OpenSearchSpanBatchWriter`.
- `tc-opensearch/pom.xml`; tests: `OpenSearchDependencyArchitectureTest`, `OpenSearchSpanBatchWriterIT`,
  `important/OpenSearchImportantFixture`, `OpenSearchImportantTraceWriterIT`, `ImportantTraceReadRepositoriesIT`,
  `OpenSearchImportantCleanupIT`, `FailingDeleteOpenSearchClient`, `OrdinaryImportantBatchLoaderIT`.
- `tc-persistence/src/main/java/.../`: `ImportantTraceWriter`, `JdbcAnalyticsRepository`,
  `JdbcImportantOperationRepository`, `JdbcImportantTraceAttributeLinks`, `JdbcImportantTraceMetadataRepository`,
  `JdbcImportantTraceReader`, `JdbcImportantTraceSummaryRepository`, `JdbcOperationProjectionRepository`,
  `RoutingTraceAttributeLinks`, `RoutingTraceReader`, `RoutingTraceSummaryRepository`.
- `tc-persistence/src/test/java/.../JdbcAnalyticsRepositoryIT.java`.
- `tc-ingester/src/main/java/.../`: `IngestService`, `IngesterConfiguration`, `important/ImportantBackfill`,
  `important/ImportantTraceIngest`, `important/ImportantTraceMaintenance`,
  `partition/OpenSearchIndexMaintainer`, `write/ResourceWriteCache`.
- `tc-ingester/src/test/java/.../`: `ImportantBackfillIT`, `ImportantBackfillPagingIT`, `ImportantRetentionIT`,
  `ImportantTraceIngestIT`, `ImportantOpenSearchProbe`, `IngesterOpenSearchCleanupExtension`, `IngestServiceIT`,
  `IngesterTestConfiguration`, `MessagingITSupport`, `MissingPartitionIT`, `OtlpRecordListenerIT`,
  `PartitionMaintainerIT`, `PostgresOutageIT`, `ReplayIT`, `SchedulerIT`, `StartupIT`,
  `partition/StartupOrderObserver`.
- `tc-query-api/src/main/java/.../`: `AnalyticsService`, `AttributeViews`, `BusinessOperationServiceImpl`,
  `OpenSearchAdaptersConfiguration`, `PersistenceAdaptersConfiguration`, `TraceAssemblerImpl`,
  `DelegatingAnalyticsRepository`, `OpenSearchOperationCriteria`.
- `tc-query-api/src/test/java/.../`: `BusinessOperationImportanceIT`, `ImportantOperationControllerIT`,
  `ImportantTraceControllerIT`, `OpenSearchFixtureCleanupExtension`, `OpenSearchOrdinaryFixture`,
  `OperationProjectorIT`, `QueryApiTestDataSourceConfiguration`, `QuerySnapshotIT`, `OpenSearchSnapshotIT`,
  `StorageContractIT`; удалён `OpenSearchImportantFixtureWriter.java`.

## Проверка

- Important writer/readers: `OpenSearchImportantTraceWriterIT` 5/5, shared OpenSearch readers 3/3,
  shared JDBC readers 5/5. `OpenSearchImportantCleanupIT` 6/6: сбой после каждой family и перед registry,
  повторный cleanup/backfill, final LIVE fencing. `OrdinaryImportantBatchLoaderIT` выполняет ровно один реальный
  mutation после spans и перед attributes и подтверждает, что он не попадает в общий snapshot;
  `OpenSearchSnapshotIT` 3/3 — service-owned PIT для
  operation criteria/membership/group values, все PIT удалены после response.
- Общая ingester последовательность: 25/25 — Collector, backfill, paging, retention, important ingest и
  `IngestServiceIT`. `OpenSearchSpanBatchWriterIT` 10/10; missing-bucket/conflict 2/2; JDBC contracts 12/12;
  `ReplayIT` + `StartupIT` 4/4. Startup подтверждает bucket coverage до запуска listeners.
- `AnalyticsControllerIT` 3/3: trace/operation scalar, AND и groups. `StorageContractIT` 5/5 с exact golden JSON.
  Important controllers, `BusinessOperationImportanceIT`, `OperationProjectorIT`, `QuerySnapshotIT` и links/snapshot
  focused проходят. `OpenSearchDependencyArchitectureTest` 2/2.
- `JdbcAnalyticsRepositoryIT` 5/5; все JaCoCo coverage checks включены и прошли, без skip-параметров.
- `mvn verify -pl tc-ingester,tc-query-api,tc-opensearch -am`: **BUILD SUCCESS**, 6:30.
  **585 tests**, 0 failures/errors/skipped: domain 173, test-infra 12, persistence 63, opensearch 82,
  starter 38, ingester 88, query-api 129; schema-changelog 0.
- Spotless применён; `git diff --check` чист.

## Отклонения и границы

- Brief указывал `conflicts=fail`; OpenSearch 3.10 принимает `abort`, поэтому используется строгий
  `conflicts=abort` без скрытия conflicts/failures.
- Нагрузки, HA, sharding, Compose/demo, PostgreSQL data migration и production dual write не выполнялись.
  Settings и operation projection не мигрированы. План, STATE, README и база знаний не изменялись; commit нет.
