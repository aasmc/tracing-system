# OpenSearch MVP Phase 2 acceptance — ACCEPT

**Verdict: ACCEPT.** Tasks 2.1–2.3 are complete. Independent review is APPROVE (`os-phase2-review.md`). No tests or load were run during acceptance; reports, source and XML were checked.

## Verified

- Complete row/document codecs preserve JSON types, unsigned IDs, nanoseconds and canonical content hashes. Natural IDs include receivedAt and remain bounded.
- Ordinary Bulk writes use deterministic concrete buckets, routing, bounded splits, per-item/shard checks, duplicate realtime GET/hash validation, classified retries and expired-bucket handling. Kafka offsets remain after full ordinary/important/work success.
- Resource documents are fanned out to every bucket containing the corresponding spans. Bucket-aware freshness prevents mixed fresh/stale batches from changing fresh seen_at/content hashes or causing endless 409 replay.
- Ordinary retention reconciles aliases before deleting concrete buckets, respects exact RetentionWindow boundaries, preserves permanent indices and stops destructive work after lease/fencing loss.
- Production has one ordinary SpanBatchWriter and no dual write/backend switch. Remaining JDBC important/work adapters belong to later phases; cross-store atomicity is not claimed.
- New infrastructure is documented in Russian; inline FQDN is absent.

## Evidence and limits

- Full clean verify: **550 tests, 0 failures/errors/skips**. Independent focused verify: **16/16 green**. `git diff --check` clean.
- Shortened retention is proven by a small real OpenSearch integration test, not a Compose/load benchmark.
- Read/query, important traces, settings and operation projection remain on existing adapters for later phases.
- One node/one primary shard/zero replicas/wait1. HA, sharding, capacity and performance are not evaluated.

**Blockers:** none.
