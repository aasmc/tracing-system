# Brief OS Phase 6 — operations, projection and analytics (MVP)

## Goal

Implement Tasks 6.1–6.3 of `agent/design-v2/11-opensearch-migration-plan.md`: versioned work queue, lease/fencing, operation projection/merge/cleanup, important operations and exact operation analytics entirely in OpenSearch. Preserve business-operation REST, linking, merge, importance and analytics semantics. One node/one primary shard/zero replicas; small functional datasets only. No load/HA/sharding, dual write or PostgreSQL data migration.

## Baseline and constraints

- Phase 0 `adf77a5`, Phase 1 `5ff33d2`, Phase 2 `0734271`, Phase 3 `a4fa19c`, Phase 4 `0142262`, Phase 5 `6404fbe`. Ordinary/important/settings are OpenSearch. JDBC remains mainly in operation work/projection/analytics.
- Follow ADR-OS-11/12 and existing `OperationWorkRequestRepository`, `OperationProjectionRepository`, `OperationProjectorIT`, `JdbcOperationProjectionRepositoryIT`, `ImportantOperationControllerIT`, `BusinessOperationServiceIT`, `JdbcAnalyticsRepositoryIT` and golden fixture.
- **Document all new production code** in Russian, especially merge/CAS/tombstones, fencing and generation resets. No FQDN. Production `tc-opensearch` must remain free of Spring JDBC.
- Remove `DelegatingAnalyticsRepository`/JDBC operation analytics from production when the OpenSearch implementation is connected. Keep shared JDBC repository tests only in their own legacy context; no production adapter duplication.

## Task 6.1 — work queue and coordination

1. Implement `OpenSearchOperationWorkRequestRepository`, `OpenSearchLeaseRepository` and focused ITs. Use one work document per trace ID with request/processed versions, pending and lastRequestedAt. Upsert always increments requestVersion and sets pending=true; `markProcessed` succeeds only when the captured requestVersion still matches, then sets processedVersion=requestVersion and pending=false.
2. Implement sorted pending streaming and bounded pages without loading the whole queue. Use CAS or a fully tested versioned stored script; if scripts are used, provision them explicitly rather than leaving placeholders. Concurrent request during project and replay after processed must not lose work.
3. Implement acquire/renew/release lease with monotonically increasing fencing token and owner/expiry. Old owners/tokens cannot overwrite newer operation/work/checkpoint state. Reuse the mechanism in ordinary maintenance instead of creating a second incompatible lease model.
4. Test concurrent request during processing, repeated processed, lease expiry, two schedulers and a simulated long stop-the-world pause. Small deterministic tests, not load. Run two-projector `OperationProjectorIT` and prove logical processing is not lost or duplicated.

## Task 6.2 — projection, merge, important operations and cleanup

1. Implement `OpenSearchOperationProjectionRepository`, `OpenSearchImportantOperationRepository` and focused ITs. One operation document contains definition, generation/fingerprint, aggregates, nested members/correlations, primary values, important expiry candidate and `mergedInto` tombstone.
2. Find affected operations by any correlation or trigger member. Select minimum UUID winner, merge sets/recompute in Java, CAS winner with current fencing token, then CAS losers into `mergedInto=winner`. On conflict reread and retry bounded. Readers resolve tombstone chains and deduplicate. Tombstones are removed only after the reader grace period.
3. Remove `REPEATABLE READ` assumptions from `OperationProjector`: each iteration rereads on conflict and marks work processed only after all definitions succeed. Keep existing `OperationLinker` graph behavior and multiple primary values, truncated pruning and OR error semantics.
4. Implement generation/fingerprint checkpoint reset: allocate new generation before paginated old-operation deletion and requeue all live ordinary+unexpired important trace IDs with bounded streams. Checkpoint is not a high-water mark that skips pending work.
5. Important operations use cursor `(startedAt,id)`, important expiry candidate plus live OpenSearch registry verification, partial-member behavior after ordinary expiry and ordinary/important cleanup. Replace the JDBC important-operation boundary; do not leave expired operations visible.
6. Test merge chains, replay after winner before tombstone, reads during merge, CAS conflicts, definition change, expired member, important member after ordinary expiry and cleanup. Run shared projection/projector/important-operation/business-operation tests and golden REST.

## Task 6.3 — exact analytics

1. Complete `OpenSearchAnalyticsRepository` operation scalar/group methods using OpenSearch operation documents and service-owned PIT. Remove production `DelegatingAnalyticsRepository` and JDBC operation analytics rather than leaving a permanent hybrid.
2. Empty criteria use `started_at` ranges; nonempty criteria use exact trace-ID intersection before joining operation members. Count distinct operations/errors and deduplicate `(operationId,groupValue)` in Java. Group values come from exact attribute streams; preserve 21-bucket overflow and `(count DESC,value)` ordering.
3. Preserve trace analytics and shared PIT across all criteria/membership/group reads. No cardinality, unchecked terms, approximate counters or partial responses.
4. Add empty/nonempty criteria, multiple spans/traces per operation, multi-value groups, errors, definition and important-window tests. Add static prohibition of dangerous builders. Run shared analytics/controller/timeout tests and full golden `StorageContractIT`.

## Verification and report

- TDD focused red→green; small datasets only. Run Spotless, `mvn verify -pl tc-ingester,tc-query-api,tc-opensearch -am` and `git diff --check`.
- Do not edit plan/STATE/README/KB and do not commit. Write `agent/orchestration/reports/os-phase6.md`: DONE/BLOCKED, files, exact tests, queue/merge/reset/important/analytics proof, remaining JDBC paths and deviations, under ~120 lines.

Return DONE/BLOCKED, changed files, verification and blockers.
