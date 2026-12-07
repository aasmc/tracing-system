# OpenSearch MVP Phase 1 acceptance — ACCEPT

**Verdict: ACCEPT.** Tasks 1.1–1.3 are complete in the user-defined MVP scope. Independent review is APPROVE (`os-phase1-review.md`). No tests, containers or load were run during this acceptance; evidence was checked from reports, source and preserved XML.

## Checklist

- Explicit client configuration: ApacheHttpClient5Transport, Jackson 3, closeable lifecycle, TLS/credentials/timeouts/bounded pool and strict validation. Conditional creation applies only to client/transport/health, never backend selection; existing JDBC starts without OpenSearch URI.
- Official singleton Testcontainers OpenSearch 3.10.1 and scoped probe/reset. Unique fixture owners prevent deletion of parallel test resources; global reset and wildcard owner are rejected.
- Versioned templates, permanent indices, deterministic UTC current/next buckets and atomic read aliases. Every template has one primary shard, zero replicas and request durability; provisioning waits for one active shard.
- Migrator runs provisioning after context creation and closes context/transport in success and failure paths. Two real runs produced identical 12 templates, 15 indices and three read aliases. Incompatible resources fail loudly.
- Russian self-contained documentation covers all new production infrastructure, including bucket/sharding distinction and later retention maintenance. Inline FQDN was removed.
- No backend switch, dual write, PostgreSQL data migration, Spring Data repositories or new JDBC transaction manager was introduced.

## Evidence and limits

- Full Phase 1 verify reported by the executor: **526 tests, 0 failures/errors/skips**, including JDBC and Phase 0 spikes.
- Independent targeted verify: **48/48 green**; `git diff --check` clean.
- Accepted is infrastructure/schema only. Document codecs, storage adapters, retention maintenance, important traces, settings, work queue and projector remain future phases.
- One node/one shard/zero replicas is an MVP limitation. HA, capacity, sharding and performance were not evaluated and are not claimed.
- Stored scripts were not added as placeholders; they remain for the functional work-queue task.

**Blockers:** none.
