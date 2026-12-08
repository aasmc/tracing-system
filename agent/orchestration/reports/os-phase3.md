# OS Phase 3 — DONE

Tasks 3.1–3.3 реализованы: strict short-lived PIT, ordinary trace/span reads, exact summaries/links,
bounded attribute intersection/autocomplete и прежний golden REST. Один node, 1 shard, 0 replicas.

## Реализация

- `OpenSearchQueryExecutor` создаёт PIT только на нужных aliases с `allow_partial_pit_creation=false`, минимальным
  keep_alive и fair query permits. `OpenSearchReadSession` удаляет PIT в `close`, строго проверяет HTTP/client errors,
  `timed_out`, failed/incomplete shards и exact total. `ignore_unavailable` не сериализуется в PIT search.
- `terminated_early` отклоняется, кроме доказанной composite-страницы с `after_key`: OpenSearch 3.10 помечает так
  штатный multi-index page boundary. Полные successful shards и exact total обязательны. Остальные early/partial
  ответы остаются ошибками. Timeout отображается в прежний `QUERY_TIMEOUT` ProblemDetail.
- `OpenSearchTraceReader` читает trace/span ID search_after с unsigned tie-breakers и retention `receivedFrom`.
  Ресурсы для trace view загружаются realtime GET по deterministic ID только из buckets показанных спанов;
  missing resource/index сохраняет прежнее absent-resource поведение. Realtime routing сохранён.
- `OpenSearchTraceSummaryRepository` выполняет streaming summaries в той же PIT с критериями: count/errors,
  start/end с исходной nanosecond precision, services и root no-parent/start/unsigned span ID. Память ограничена
  1000 документами страницы и 100 summaries; approximate counters и truncated terms не используются.
- `OpenSearchTraceAttributeLinks` реализует exact pairs и correlations без N+1, source filtering, late bridge.
- `TraceIdCursorStream` использует composite `trace_id DESC` и returned `after_key`; `IntersectingTraceIdStream`
  делает bounded k-way merge, дедуплицирует критерии и останавливается на `limit+1`. Публичный cursor содержит
  только trace ID, PIT не утекает в API. `OpenSearchAttributeKeyRepository` даёт exact key/value autocomplete,
  prefix только для values и `limit+1` overflow detection.
- Trace analytics сохраняет golden counts/groups: exact IDs/errors/group values из OpenSearch, до 21 группы.
  `AnalyticsService.aggregate` и business-operation `operation`/`operationsOf` используют один
  `OpenSearchReadSession` на весь response: criterion, scalar/group/error, summary и linking-values чтения видят один
  PIT; important summaries/links остаются JDBC. Search-after для groups/links использует только общие mapped
  tie-breakers. JDBC operation projection остаётся, а `OpenSearchRequeueOperationWorkRequestRepository` дополняет
  initial requeue ordinary IDs; important/settings/operations adapters не переносились.

## Изменённые файлы

- Query infrastructure: `tc-opensearch/.../query/OpenSearchQueryExecutor.java`, `OpenSearchReadSession.java`,
  `OpenSearchQueryExceptionTranslator.java`, `OpenSearchQueries.java`.
- Readers/search: `OpenSearchTraceReader.java`, `OpenSearchTraceSummaryRepository.java`,
  `OpenSearchTraceAttributeLinks.java`, `TraceIdCursorStream.java`, `IntersectingTraceIdStream.java`,
  `OpenSearchAttributeSearchRepository.java`, `OpenSearchAttributeKeyRepository.java`,
  `OpenSearchAnalyticsRepository.java`, `OpenSearchRequeueOperationWorkRequestRepository.java`.
- Codec: `SpanDocument.java`, `ResourceDocument.java` — явный snake_case `_source` round-trip.
- Query configuration/services: `OpenSearchAdaptersConfiguration.java`, `OpenSearchQueryExceptionHandler.java`,
  `QueryApiApplication.java`, `PersistenceAdaptersConfiguration.java`, `QueryProperties.java`, `application.yaml`,
  `AttributeSearchImpl.java`, `TraceAssemblerImpl.java`, `AnalyticsService.java`,
  `BusinessOperationServiceImpl.java`, `AttributeKeysCache.java`.
- Persistence routing: `RoutingTraceReader.java`, `RoutingTraceSummaryRepository.java`,
  `RoutingTraceAttributeLinks.java`; neutral ordinary qualifiers и `PersistenceTestApplication.java` для JDBC tests.
- Новые functional IT: `OpenSearchQueryExecutorIT`, `OpenSearchTraceReaderIT`,
  `OpenSearchTraceSummaryRepositoryIT`, `OpenSearchTraceAttributeLinksIT`, `IntersectingTraceIdStreamIT`,
  `OpenSearchAttributeSearchRepositoryIT`, `OpenSearchAttributeKeyRepositoryIT`.
- Query fixtures: `OpenSearchQueryFixtureWriter`, `OpenSearchImportantFixtureWriter`, `OpenSearchOrdinaryFixture`,
  `OpenSearchFixtureCleanupExtension`, `TimeoutOpenSearchClient`, `MutatingOpenSearchClient`,
  `OpenSearchSnapshotIT`; обновлены `QueryApiIT`,
  `QueryApiTestDataSourceConfiguration`, `StorageContractIT`, `OperationProjectorIT`, `AnalyticsControllerIT`,
  `ImportantTraceControllerIT`, `ImportantOperationControllerIT`, `BusinessOperationImportanceIT`,
  `ProblemDetailIT`, `QueryTimeoutIT`, `AnalyticsTimeoutIT`, `QuerySnapshotIT`.

## Red/green evidence

- Начальный focused red выявил одноразовый `SearchRequest.Builder`, запрет routing в PIT, camelCase/snake_case
  record mismatch, mixed mapping и aggregate timestamp truncation. Исправлены request `toBuilder`, explicit codec
  round-trip и exact query/read paths; assertions не ослаблялись.
- Focused Phase 3: **14/14** — success/error/timeout PIT cleanup, index deletion during paging, partial shard
  failure, split-trace readers, exact root/services, IdP links, disjoint streams, autocomplete.
- `OpenSearchAttributeSearchRepositoryIT`: 8 критериев, duplicates, disjoint/exhaustion, exact page boundary,
  late spans и **100 малых страниц без дублей/пропусков**. `OpenSearchAttributeKeyRepositoryIT`: exact distinct
  keys/values, prefix и limit.
- `OpenSearchSnapshotIT`: **2/2** — запись между error/group-values не добавляет `beta` в analytics response;
  запись между summary/linking values не меняет span count и исходные links operation. Оба теста подтверждают пустой
  `getAllPits()` после response. Focused вместе с `StorageContractIT`: **7/7**.
- `StorageContractIT`: **5/5** — точный JSON, cursors, dataAsOf, empty pages, analytics, settings/operations,
  important fallback и исходный 503 ProblemDetail. `RestWiringSmokeIT`, `TraceAssemblerIT`, `AttributeSearchIT`: 21/21.
- `mvn verify -pl tc-query-api,tc-opensearch -am`: **BUILD SUCCESS**, 3:20; **438 tests**, 0 failures/errors/skipped.
  По модулям: domain 173, test-infra 12, persistence 62, opensearch 64, query-api 127.
- Spotless проходит; `git diff --check` чист.

## Отклонения и границы

- OpenSearch 3.10 запрещает `routing` в PIT search. В one-shard MVP используется exact `trace_id` filter;
  routing в realtime GET/write/CAS сохранён. Между страницами используется returned PIT/after values.
- `QuerySnapshotIT` ordinary-drop теперь подтверждает отказ частичного view при удалении bucket после создания PIT,
  а не старый успешный частичный ответ. Important snapshot tests сохранены.
- Test-only important fixture собирает children из OpenSearch для текущих JDBC important readers. Production
  important/settings/operations adapters остались прежними; PostgreSQL data migration и dual write не выполнялись.
- Нагрузки, HA, sharding и Compose/demo не запускались. План, STATE, README и база знаний не изменялись; commit нет.
