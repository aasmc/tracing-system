# OpenSearch MVP Phase 4 acceptance — ACCEPT

**Verdict: ACCEPT.** Tasks 4.1–4.3 are complete. Independent review is APPROVE (`os-phase4-review.md`). Reports, source and XML were checked without new load or tests.

## Verified

- Important registry/copies merge current batch and previous state with min firstReceivedAt, max lastReceivedAt and OR errors. Expiry changes only for genuinely new rule IDs; replay and retention edits do not move existing expiry.
- Late spans and DELETING writes follow CAS/fencing rules. Readers, search and stats require a live unexpired registry; children without it are invisible.
- Important loader uses one PIT for all ordinary families. Operation analytics uses the service-owned PIT through criteria/membership/group values. Real mutation tests prove snapshot consistency and PIT cleanup.
- Cleanup CAS-transitions to DELETING, deletes children first and registry last with repeated token/final state checks. Partial retries are safe; recreated LIVE data cannot be deleted by an old cleanup.
- Backfill reads only live OpenSearch documents, is bounded and idempotent. Important operations and exact golden REST remain functional.
- Production `tc-opensearch` has no Spring JDBC/JdbcAnalyticsRepository, protected by ArchUnit. There is no dual write or PostgreSQL data migration.
- New registry/cleanup code is documented in Russian; no new FQDN.

## Evidence and limits

- Full verify: **585 tests, 0 failures/errors/skips**. Independent focused: **15/15 green**, dependency architecture 2/2. `git diff --check` clean.
- OpenSearch 3.10 uses strict `conflicts=abort`; conflicts/failures are not hidden. Retention is verified with a small integration dataset, not Compose/load.
- Settings and operation projection remain JDBC until their phases. Advisory lock/work-request decorators are not claimed as OpenSearch dependencies.
- One node/one primary shard/zero replicas; HA, sharding and performance are not evaluated.

**Blockers:** none.
