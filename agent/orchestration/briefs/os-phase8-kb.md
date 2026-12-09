# Brief OS Phase 8.2 — dynamic OpenSearch knowledge base

## Goal

Update only `docs/knowledge-base/index.html` after Task 8.1 commit `00f2a07` so readers can understand the actual OpenSearch-only system without reading every source file. Follow the project `tcs-knowledge-base` skill in full; invoke it before editing.

## Required changes

1. Re-read the changed modules and replace all current PostgreSQL/JDBC/Liquibase/partition/transaction content with actual OpenSearch behavior. No current PostgreSQL sections or `tc-schema-changelog`/`tc-schema-migrator` modules. Include the real `tc-opensearch` and `tc-opensearch-migrator` modules.
2. Keep one top-level section per real reactor module: starter, tc-domain, tc-persistence, tc-opensearch, tc-opensearch-migrator, tc-test-infra, tc-ingester, tc-query-api. Preserve unaffected useful sections where possible.
3. Explain with code paths: versioned templates/provisioning, concrete receivedAt buckets (not sharding), deterministic document IDs/content hashes, Bulk item/shard checks and 409 GET, resource fan-out/freshness, strict PIT/read sessions, composite k-way intersection, important registry/copies/DELETING cleanup, settings CAS, work queue/lease history, projection merge/tombstones, exact analytics and single-node demo/readiness including important operation wait.
4. Document the fixed important-operation flicker and time UI behavior only as actual implemented behavior. One node/one primary shard/zero replicas; no performance/HA/sharding/TLS/RBAC production or snapshot-restore claims. Explicitly state no PostgreSQL data migration/dual write.
5. Keep/extend autonomous inline SVG animations reflecting real flows. Auto-start/repeat only while visible, pause when hidden, honor prefers-reduced-motion with a meaningful static overview, support pause/resume without requiring it. Every animation needs a clear static caption and code-grounded steps.
6. Update footer to the current update date and commit `00f2a07` (or later code commit if one exists at edit time). Use Russian, self-contained text without ADR/plan/conversation references.

## Verification

- Open the final file via `file://` in real Chromium at desktop and mobile widths. Verify anchors/navigation, no horizontal overflow, no JS errors, animation auto-start/repeat and pause/resume, and correct reduced-motion output. Delete temporary screenshots after inspection.
- Validate HTML structure/local references and `git diff --check`. Do not change production code, README/design docs, plan or STATE and do not commit.
- Write `agent/orchestration/reports/os-phase8-kb.md`: DONE/BLOCKED, changed sections/flows, browser evidence and remaining limits.

Return DONE/BLOCKED and verification.
