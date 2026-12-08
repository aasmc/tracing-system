# OS Phase 6 — DONE

Tasks 6.1–6.3 реализованы: versioned work queue, общий lease/fencing, operation projection/merge/tombstone/reset,
important operations и exact operation analytics перенесены в OpenSearch. Оба замечания независимого ревью исправлены,
полный verify зелёный.

## Реализация

- `OpenSearchOperationWorkRequestRepository` хранит один work document на trace ID. Upsert увеличивает
  `request_version`, ставит `pending=true`; processed CAS закрывает только captured version. Pending читается bounded
  ASC page. Completed cleanup удаляет только pending=false с `version_conflicts=0`, requeue объединяет bounded
  ordinary и live important streams.
- `OpenSearchLeaseRepository` реализует acquire/renew/release/current/validate с монотонным fencing token.
  Один механизм используется operation projector/work/checkpoint и ordinary retention. Старый owner/token после
  expiry или stop-the-world не проходит validate и не пишет новое состояние. Release сохраняет expired snapshot с
  прежним token, поэтому release→reacquire строго увеличивает epoch вместо сброса на 1.
- `OperationDocumentStore` всегда фильтрует concrete operation `_index`, включая `definitionName=null` в mixed
  `attribute+span+operation` PIT. Необязательный definition filter добавляется поверх обязательного family filter.
- `OperationDocument` содержит definition/fingerprint/generation, агрегаты, nested members/correlations, primary
  values, important expiry candidate и mergedInto. Merge выбирает минимальный UUID, пересчитывает Java aggregate,
  пишет winner CAS, затем losers tombstones. Conflict вызывает полное перечитывание до 5 попыток; transport failures
  не считаются conflict. Readers разрешают цепочки и дедуплицируют winner.
- Checkpoint generation выделяется до paginated удаления старой проекции. OperationProjector больше не использует
  JDBC transaction/REPEATABLE READ/advisory lock. Work закрывается только после всех definitions. Tombstones
  удаляются после одноминутного reader grace; important cleanup проверяет live registry каждого member.
- `OpenSearchImportantOperationRepository` использует `(startedAt,id)` cursor, candidate expiry и live registry.
  Expired operations невидимы до cleanup, partial members после ordinary expiry сохраняются.
- `OpenSearchAnalyticsRepository` реализует trace/operation scalar/groups без cardinality. Пустые criteria идут по
  started_at, непустые — через exact trace-ID intersection. Operations/errors distinct, группы дедуплицируются по
  `(operationId,value)`, сортировка `(count DESC,value)`, читается 21 bucket. AnalyticsService открывает общий PIT
  `attribute+span+operation`; mixed sort использует family filters/unmapped_type.
- `DelegatingAnalyticsRepository`, `OpenSearchOperationCriteria` и JDBC requeue decorator удалены. Production не
  регистрирует JDBC work/projection/important-operation/analytics адаптеры и не выполняет dual write.

## Новые файлы

- `tc-opensearch/src/main/java/.../operation/`: `OperationHttpClient`, `OpenSearchLeaseRepository`,
  `OpenSearchOperationWorkRequestRepository`, `OperationDocument`, `OperationDocumentStore`,
  `OpenSearchOperationProjectionRepository`, `OpenSearchImportantOperationRepository`.
- `tc-opensearch/src/test/java/.../operation/`: `OpenSearchLeaseRepositoryIT`,
  `OpenSearchOperationWorkRequestRepositoryIT`, `OpenSearchOperationProjectionRepositoryIT`.
- `tc-opensearch/src/test/java/.../query/OpenSearchAnalyticsRepositoryIT.java`.
- Удалены `OpenSearchRequeueOperationWorkRequestRepository`, `DelegatingAnalyticsRepository`,
  `OpenSearchOperationCriteria`.

## Изменённые файлы

- `tc-opensearch/src/main/java/.../query/`: `OpenSearchAnalyticsRepository`, `OpenSearchAttributeSearchRepository`,
  `OpenSearchQueries`, `IntersectingTraceIdStream`, `TraceIdCursorStream`;
  `schema/OpenSearchIndexRepository`.
- `tc-opensearch/src/test/java/.../`: `OpenSearchDependencyArchitectureTest`,
  `schema/OpenSearchIndexRepositoryIT`.
- `tc-persistence/src/main/java/.../`: `OperationProjectionRepository`, `OperationWorkRequestRepository`.
- `tc-ingester/src/main/java/.../`: `IngesterConfiguration`, `partition/OpenSearchIndexMaintainer`.
- `tc-ingester/src/test/java/.../`: `IngesterOpenSearchCleanupExtension`, `OpenSearchIndexMaintainerIT`.
- `tc-query-api/src/main/java/.../`: `AnalyticsService`, `OpenSearchAdaptersConfiguration`,
  `PersistenceAdaptersConfiguration`, `OperationProjector`.
- `tc-query-api/src/test/java/.../`: `AnalyticsControllerIT`, `AnalyticsTimeoutIT`,
  `BusinessOperationControllerIT`, `BusinessOperationImportanceIT`, `ImportantOperationControllerIT`,
  `OpenSearchFixtureCleanupExtension`, `OperationProjectorIT`, `StorageContractIT`.

## Доказательства

- Queue/lease 6/6: sorted pending, stale markProcessed, replay, repeated processed, completed cleanup, acquire/
  renew/release, release→reacquire с token 3 и отказ старой epoch, два scheduler после expiry, stop-the-world.
- Projection 4/4: merge chain/min UUID/replay, искусственный 409 с полным retry, чтение между winner и tombstone,
  fencing takeover/reset, important expiry и tombstone grace.
- `OperationProjectorIT` 9/9, включая два независимых projector instances с разными owners: один логический drain,
  обе очереди пусты, нет дублей. Initial/fingerprint requeue восстанавливает important-only traces после cleanup.
- `OpenSearchAnalyticsRepositoryIT` 3/3: empty/nonempty criteria, definition/errors, multi-value groups, 21
  buckets и реальная projection all-definitions в mixed PIT без mock. `AnalyticsControllerIT` 3/3,
  `AnalyticsTimeoutIT` 2/2. Static guard запрещает CardinalityAggregation.
- `OperationProjectorIT` 9/9, `BusinessOperationServiceIT` 7/7, `StorageContractIT` 5/5 с exact golden REST.
- ImportantOperationController, BusinessOperationController/Importance, OpenSearchSnapshotIT, QuerySnapshotIT,
  ImportantTraceIngestIT, ImportantBackfillIT и OpenSearchIndexMaintainerIT прошли.

## Проверка

- TDD red: focused work/lease и projection тесты сначала не компилировались из-за отсутствующих классов.
- `mvn -pl tc-opensearch -am -Dit.test=OpenSearchLeaseRepositoryIT,OpenSearchOperationWorkRequestRepositoryIT -Dfailsafe.failIfNoSpecifiedTests=false -DfailIfNoTests=false verify` — 6/6 зелёные.
- `mvn -pl tc-opensearch -am -Dit.test=OpenSearchOperationProjectionRepositoryIT -Dfailsafe.failIfNoSpecifiedTests=false -DfailIfNoTests=false verify` — **BUILD SUCCESS**, 4/4.
- `mvn -pl tc-opensearch -am -Dit.test=OpenSearchAnalyticsRepositoryIT -Dfailsafe.failIfNoSpecifiedTests=false -DfailIfNoTests=false verify` — 2/2 зелёные.
- `mvn -pl tc-query-api -am -Dit.test=OperationProjectorIT,BusinessOperationServiceIT -Dfailsafe.failIfNoSpecifiedTests=false -DfailIfNoTests=false verify` — 15/15 зелёных.
- `mvn -pl tc-query-api -am -Dit.test=StorageContractIT -Dfailsafe.failIfNoSpecifiedTests=false -DfailIfNoTests=false verify` — **BUILD SUCCESS**, 5/5.
- `mvn verify -pl tc-ingester,tc-query-api,tc-opensearch -am` — **BUILD SUCCESS**, 17:49.
  **603 tests**, 0 failures/errors/skipped по свежим XML: domain 173, test-infra 12, persistence 63,
  opensearch 102, starter 38, ingester 85, query-api 130; schema-changelog 0. JaCoCo checks включены и прошли.
- `mvn -pl tc-ingester,tc-query-api,tc-opensearch -am spotless:check` — **BUILD SUCCESS**; `git diff --check` чист.

## Оставшиеся JDBC пути и границы

- Production сохраняет только `JdbcPartitionRepository` для metadata `data_partition` и JDBC transaction/read
  infrastructure query-api. Operation work/projection/important operations/analytics данных в PostgreSQL нет.
  Legacy `tc-persistence` JDBC repositories/tests оставлены в собственном контексте и не регистрируются production.
- Нагрузки, HA/sharding, Compose/demo и PostgreSQL data migration не выполнялись. План, STATE, README и KB не
  изменялись. Commit нет.
