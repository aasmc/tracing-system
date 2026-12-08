# Independent final re-review — OpenSearch Phase 6 MVP (Tasks 6.1–6.3)

**Verdict: APPROVE**  
**Risk: LOW**

Both previously reported MAJOR findings are fixed in the actual source and covered by meaningful regressions. No new mixed-PIT or expired-lease lifecycle problems were found. The earlier queue, projection, important-operation, production-wiring and documentation checks remain valid.

## Findings

No open critical, major or minor findings.

## Resolved findings

### Mixed-PIT all-definitions analytics is constrained to operation documents

**Location:** `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/operation/OperationDocumentStore.java:98-133`.

Every service-owned scan now includes an exact `_index = <prefix>-operation-v1` term. The optional `definition_name` predicate is composed with that family filter, including the `definitionName == null` branch. Span and attribute documents can no longer reach `OperationDocument.fromJson`, while bounded PIT/search_after and tombstone resolution are unchanged.

`OpenSearchAnalyticsRepositoryIT.java:137-158` now uses the real `OpenSearchOperationProjectionRepository`, not the mock used by the older fixture. It projects two definitions and verifies all-definitions scalar/group analytics with both empty and nonempty criteria in the mixed PIT. Assertions cover exact operation/error counts and `(operationId,value)` deduplication. The separate 21-bucket test remains intact.

### Release/reacquire preserves monotonic fencing history

**Location:** `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/operation/OpenSearchLeaseRepository.java:38-64`, `:87-103`.

`release` now CAS-updates the existing lease to an expired snapshot instead of deleting it. The token and original acquisition metadata remain available to the next acquire, which allocates `existing.fencingToken() + 1`. `current`, `renew` and `validate` continue to reject the expired/released epoch.

`OpenSearchLeaseRepositoryIT.java:61-84` proves token 2 → release → token 3 and stale validation failure. No production cleanup deletes expired lease snapshots; retaining them is intentional and prevents the former token reset. Test-only fixture cleanup does not affect production semantics.

## Previously confirmed behavior

- Versioned pending/upsert and captured-version `markProcessed` prevent lost concurrent work; repeated processed is idempotent and completed cleanup aborts on conflicts.
- Acquire/renew/takeover, stop-the-world validation and ordinary-retention fencing remain CAS-based with unique production projector owners.
- Projection selects minimum affected UUID, recomputes aggregates in Java, CAS-writes winner before tombstones and retries conflicts with full affected-document rereads. Tombstone chains resolve and deduplicate winners.
- Generation resets precede old-operation deletion; bounded ordinary/live-important requeue does not use checkpoint as a high-water mark. Projector has no JDBC transaction dependency.
- Important operations preserve `(startedAt,id)` cursor behavior, live-registry verification, partial members after ordinary expiry, expiry cleanup and tombstone grace.
- Exact operation analytics uses trace intersections, distinct operations/errors, Java group deduplication and 21 buckets without cardinality or partial responses.
- Production contains no `DelegatingAnalyticsRepository`, JDBC operation boundaries or dual write. Legacy JDBC tests remain isolated. New production code is documented in Russian and no new production FQDN was found.

## Independent verification of the fixes

Ran without load:

```text
mvn verify -pl tc-opensearch -am \
  -Dit.test=OpenSearchLeaseRepositoryIT,OpenSearchAnalyticsRepositoryIT \
  -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false
```

Result: **BUILD SUCCESS**. Fresh Failsafe XML confirms **6/6 tests**, zero failures/errors/skips:

- `OpenSearchLeaseRepositoryIT`: 3/3, including release/reacquire and stop-the-world.
- `OpenSearchAnalyticsRepositoryIT`: 3/3, including real-projection all-definitions mixed-PIT scalar/group checks and 21-bucket overflow.

The same reactor confirms `OpenSearchDependencyArchitectureTest` 3/3. `git diff --check 6404fbe --` is clean. Earlier independent focused verification also passed queue/projection/legacy JDBC contracts, ordinary maintenance, `OperationProjectorIT` 9/9, `QuerySnapshotIT` 5/5 and golden/important/analytics 10/10. The implementer-reported full 603-test run was not independently rerun.

No source code, plan or STATE was modified, no load test was run, and no commit was created; only this review report was updated.
