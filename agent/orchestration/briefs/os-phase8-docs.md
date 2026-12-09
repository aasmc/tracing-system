# Brief OS Phase 8.2 — user documentation and runbook

## Goal

Complete the documentation portion of Task 8.2 after Task 8.1 commit `00f2a07`. Make all user-facing documentation match the actual OpenSearch-only implementation and functional single-node MVP. Do not describe historical PostgreSQL as the current backend or claim deferred HA/performance/restore features.

## Scope

1. Update root `README.md`, `opentelemetry-demo/README.md`, `CLAUDE.md`, `agent/design-v2/README.md`, `01-technology-overview.md`, `02-high-level-design.md`, `03-low-level-design.md`, `04-storage-design.md`, `08-er-diagrams.md`. Read actual current code/config; code wins over the old plan.
2. Replace PostgreSQL architecture, partitions, JDBC transactions, Liquibase, SQL queries, roles, datasource fallback and PostgreSQL test/run commands with factual OpenSearch indices/templates, concrete receivedAt buckets, deterministic Bulk/create, PIT, CAS/fencing, settings documents, operation projection/tombstones, important registry/cleanup and OpenSearch Testcontainers/migrator.
3. State explicitly that implementation starts from empty OpenSearch storage and contains no PostgreSQL data migration, dual write, shadow consumer or reverse export. Old PostgreSQL volumes/backups are not read or deleted.
4. Document one OpenSearch node, one primary shard and zero replicas per index as the MVP boundary. HA, sharding, production sizing, profile-M, TLS/RBAC production profile and snapshot restore are deferred, never presented as completed. Keep ordinary/important retention and functional demo commands accurate.
5. Create `deploy/opensearch/runbook.md`: exact startup/health/provisioning, demo users/UI, useful identifiers and checks, index inspection, metrics/alerts relevant to current code, NRT behavior, retention and cleanup, no backfill/shadow/reverse export. Snapshot/TLS/RBAC production topics must be explicitly deferred, not promised as tested.
6. Update actual repository structure/revision statements if the old text claims an independent nested git repository or stale SHAs that no longer match reality. Verify from `git rev-parse --show-toplevel` and current HEAD rather than guessing.
7. Preserve useful verified evidence/history as history, but do not present old PostgreSQL counts as current implementation status. Mark current verification results from Task 8.1 and UI duration fix accurately (TCS 513, demo 12, Python 25, UI 74).
8. Check all local Markdown links, `git diff --check`, and scan for remaining current-tense PostgreSQL claims. Do not change production code, plan, STATE or KB HTML in this packet and do not commit.
9. Write `agent/orchestration/reports/os-phase8-docs.md`: DONE/BLOCKED, updated files, key corrections, link/scan results and any remaining intentional historical references.

Return DONE/BLOCKED, files and verification.
