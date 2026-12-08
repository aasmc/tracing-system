# OpenSearch MVP Phase 3 acceptance — ACCEPT

**Verdict: ACCEPT.** Tasks 3.1–3.3 are complete. Independent review is APPROVE (`os-phase3-review.md`). Reports, source and preserved XML were checked without new tests or load.

## Verified

- Short-lived PIT sessions use exact aliases, bounded keep-alive/permits and guaranteed cleanup. Partial PIT/search, failed/skipped/incomplete shards, timeouts and inexact totals are rejected; existing ProblemDetail is preserved.
- Ordinary trace/span readers, bucket-local resources, exact summaries and attribute links preserve IDs, ordering, timestamp precision and absent-resource behavior.
- Attribute search uses bounded composite `trace_id DESC` streams and k-way intersection. Autocomplete uses exact composite pages and limit+1 overflow detection; no approximate counters or hidden truncation.
- Analytics and business-operation reads share one PIT across all related criterion/scalar/group/error/summary/link reads. Real writes between reads do not change the response snapshot and PIT cleanup is proven.
- Golden `StorageContractIT` preserves exact REST JSON, cursors, analytics, important fallback and errors. Production has no dual write/read; important/settings/operations remain on current adapters.
- New infrastructure is documented in Russian; no new inline FQDN.

## Evidence and limits

- Full verify: **438 tests, 0 failures/errors/skips**. Independent focused: **7/7 green** including `OpenSearchSnapshotIT` 2/2 and golden 5/5. `git diff --check` clean.
- PIT search omits routing because OpenSearch 3.10 rejects it; one-shard MVP uses exact filters. Realtime resource GET keeps routing and is outside the distributed snapshot.
- `terminated_early` is accepted only for a proven composite page boundary with after_key, full shards and exact total. Other early/partial responses fail.
- HA, sharding, performance and Compose deployment are not evaluated in this phase.

**Blockers:** none.
