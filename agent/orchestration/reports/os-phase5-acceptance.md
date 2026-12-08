# OpenSearch MVP Phase 5 acceptance — ACCEPT

**Verdict: ACCEPT.** Task 5.1 is complete. Independent review is APPROVE (`os-phase5-review.md`). Reports, source and XML were checked without new load or tests.

## Verified

- Rules/widgets are single documents with exact criteria order, enabled state, domain version and nanosecond timestamps.
- Create uses deterministic `_create`; update/delete verify domain version and CAS seqNo/primaryTerm. Mutations use refresh=wait_for and wait_for_active_shards=1. Concurrent races, duplicate IDs, missing documents/indexes and transport errors preserve existing 404/409/storage semantics.
- ImportantRulesCache loads a fresh bounded PIT/search_after snapshot per ingest batch. Mutations between pages do not leak into the current snapshot; errors do not fall back to stale/empty rules.
- RuntimeSettingsRevisionRepository, JDBC implementation and increment calls are removed. One settings adapter per port is registered; no dual write or Spring JDBC exists in production `tc-opensearch`.
- Retention edits do not recalculate existing expiry. Shared settings, authorization and golden CRUD contracts pass. New code is documented in Russian; no new FQDN.

## Evidence and limits

- Full verify: **588 tests, 0 failures/errors/skips**. Independent focused: **43/43 green**, cache 3/3, dependency architecture 2/2. `git diff --check` clean.
- Legacy SQL table/changelog remains only as unmigrated legacy; production code does not use it and no replacement revision document exists.
- Operation projection/work requests remain JDBC until Phase 6. JDBC rollback is not a distributed transaction over OpenSearch.
- One node/one primary shard/zero replicas; HA, sharding and performance are not evaluated.

**Blockers:** none.
