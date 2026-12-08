# Independent review — OpenSearch Phase 5 Task 5.1 MVP

**Verdict: APPROVE**  
**Risk: LOW**

The implementation satisfies the Task 5.1 MVP contract. No critical, major or minor findings remain in the reviewed diff from `0142262`. Settings CRUD/CAS semantics, revision-free snapshot consistency, production wiring, important expiry and golden REST behavior are supported both by source inspection and independent focused verification.

## Findings

No open findings.

## Reviewed behavior and evidence

### Single-document settings, ordering and timestamps

- `SettingsDocuments.java:29-117` stores each rule/widget and all criteria in one JSON document with deterministic kind/id, enabled state, domain version and ISO-8601 timestamps. `created_at`/`updated_at` retain nanosecond precision through the existing `date_nanos` mapping.
- `SettingsDocuments.java:109-116`, `:124-135` persists criteria as an ordered array plus validated positions and reconstructs the exact domain order. Nullable widget fields are written explicitly at `:57-72`.
- `ImportantRuleSettingsService` and `AnalyticsSettingsService` preserve `createdAt`, increment the domain version on update and set `updatedAt` from the application clock. `StorageContractIT.java:306-427` checks exact golden create/update/list JSON, timestamps and criteria order for both types.

### Deterministic create, CAS and error semantics

- `OpenSearchSettingsStore.java:65-76` uses only deterministic `_create`; HTTP 409 becomes `DuplicateKeyException`, mapped to the existing 409 `SETTINGS_VERSION_CONFLICT` by `QueryApiExceptionHandler`.
- Realtime GET returns `_source`, `_seq_no` and `_primary_term` at `OpenSearchSettingsStore.java:50-63`. Update/delete independently check the current domain version and then write with `if_seq_no`/`if_primary_term` at `:78-108`, `:139-146`.
- All successful create/update/delete mutations use `refresh=wait_for` and `wait_for_active_shards=1`; immediate list visibility is covered by repository and service tests.
- Missing documents and expected CAS 404/409 responses follow the existing false/404/conflict contracts. Missing index and transport failures remain storage errors (`OpenSearchSettingsStore.java:152-200`) rather than becoming stale versions.
- `OpenSearchSettingsRepositoriesIT.java:109-130` performs real concurrent update/update and update/delete CAS races with exactly one winner. `:150-179` proves transport and missing-index failures are not masked. `SettingsServicesIT` and `SettingsControllerIT` confirm exact domain 404/409 behavior and authorization.

### Revision-free bounded rules snapshots

- `OpenSearchSettingsStore.java:110-137` reads bounded pages in one try-with-resources PIT using `search_after`; the unique id is the final sort key. Production page size is 100 with a hard constructor bound of 1..1000.
- `OpenSearchImportantRuleRepository.java:30-63` exposes full snapshots in `name,id` order with exact criteria. `ImportantRulesCache.java:20-27` creates a fresh immutable snapshot on every call, filters disabled rules and propagates read failures; there is no revision shortcut or previous-snapshot fallback.
- `OpenSearchSettingsRepositoriesIT.java:181-205` performs a real update after the first `search_after` page: the current PIT retains version 1 while realtime GET observes version 2. `ImportantRulesCacheTest` verifies fresh loads, disabled filtering and failure propagation.
- Production `RuntimeSettingsRevisionRepository` and `JdbcRuntimeSettingsRevisionRepository` are deleted, and no production Java references or `increment()` calls remain. The legacy SQL table/changelog/grants remain only because PostgreSQL data migration is explicitly out of scope; no replacement revision document was introduced.

### Wiring, retention, documentation and dependencies

- Query wiring registers only OpenSearch rule/widget adapters (`OpenSearchAdaptersConfiguration.java:39-51`); JDBC settings imports are removed from `PersistenceAdaptersConfiguration`. Ingester registers only `OpenSearchImportantRuleRepository` and the revision-free cache (`IngesterConfiguration.java:133-145`). Operation projection/work requests/partitions remain allowed JDBC dependencies.
- No settings dual write was found. `tc-opensearch` has no Spring JDBC dependency; `OpenSearchDependencyArchitectureTest` passes 2/2.
- Existing important writer/expiry logic is unchanged. The ingester fixtures now perform proper versioned rule updates, and the focused ingest/backfill/retention tests confirm enable/disable/update/delete visibility, domain-version backfill paging and no recalculation of existing expiry after retention edits.
- New production settings classes and snapshot behavior are documented in Russian. No inline FQDN was found in the reviewed production delta. No mapping extension was necessary.

## Independent verification

Ran without load:

```text
mvn verify -pl tc-ingester,tc-query-api,tc-opensearch -am \
  -Dit.test=SettingsRepositoriesIT,OpenSearchSettingsRepositoriesIT,SettingsServicesIT,SettingsControllerIT,StorageContractIT,ImportantTraceIngestIT,ImportantBackfillIT,ImportantBackfillPagingIT,ImportantRetentionIT \
  -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false
```

Result: **BUILD SUCCESS**. Fresh Failsafe XML reports confirm **43/43 selected integration tests**, zero failures/errors/skips:

- Legacy JDBC `SettingsRepositoriesIT`: 3/3; OpenSearch settings repositories: 6/6.
- Settings services: 5/5; settings controller/security: 6/6; golden storage contract: 5/5.
- Important ingest: 11/11; backfill: 5/5; backfill paging: 1/1; retention: 1/1.

Additionally, current Surefire XML confirms `ImportantRulesCacheTest` 3/3 and `OpenSearchDependencyArchitectureTest` 2/2. Spotless/JaCoCo reactor checks passed. `git diff --check 0142262 --` is clean. The implementer-reported full 588-test run was not independently rerun or used as a substitute for this focused verification.

No source code, plan or STATE was modified, no load test was run, and no commit was created; only this review report was written.
