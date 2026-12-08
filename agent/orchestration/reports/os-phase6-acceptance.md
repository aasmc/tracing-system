# OpenSearch MVP Phase 6 acceptance — ACCEPT

**Verdict: ACCEPT.** Tasks 6.1–6.3 are complete. Independent review is APPROVE (`os-phase6-review.md`). Reports, source and XML were checked without new load or tests.

## Verified

- Work documents preserve request/processed versions and pending state. Concurrent requests are not lost; processed cleanup and bounded ordinary+important requeue are correct.
- Lease acquire/renew/release preserves monotonic fencing history. Release stores an expired snapshot; reacquire increases the token and stale owners fail validation.
- Projection merges into the minimum UUID with CAS retry, tombstone-chain resolution, generation reset and bounded cleanup. Projector no longer depends on JDBC transaction/REPEATABLE READ/advisory lock.
- Important operations use keyset, live registry checks and partial-member behavior. Exact analytics counts distinct operations/errors, deduplicates operation/value and shares one PIT. All-definitions scans always filter the operation index.
- DelegatingAnalyticsRepository, OpenSearchOperationCriteria and JDBC operation/requeue production boundaries are removed. No dual write or Spring JDBC exists in `tc-opensearch`; dangerous cardinality builders are statically prohibited.
- Golden REST, business-operation, projector, analytics and snapshot contracts pass. New code is documented in Russian; no new FQDN.

## Evidence and limits

- Full verify: **603 tests, 0 failures/errors/skips**. Independent focused: **6/6 green**, dependency architecture 3/3. `git diff --check` clean.
- Production still has JDBC data-partition metadata and transaction/read infrastructure for Phase 8 removal; operation work/projection/important-operation/analytics data is no longer in PostgreSQL.
- Expired lease snapshots intentionally preserve fencing history. Tombstones are removed only after reader grace. Scale/performance is not evaluated.
- One node/one primary shard/zero replicas; HA, sharding and Compose are not evaluated in this phase.

**Blockers:** none.
