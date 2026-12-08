# Brief OS Phase 4 — important traces (MVP)

## Goal

Implement Tasks 4.1–4.3 of `agent/design-v2/11-opensearch-migration-plan.md`: important registry, copies, readers/search, live backfill and safe cleanup entirely in OpenSearch. Preserve important trace semantics after ordinary expiry without changing REST. One node/one primary shard/zero replicas; small functional datasets only. No load/HA/sharding, dual write or PostgreSQL data migration.

## Baseline and constraints

- Phase 0 `adf77a5`, Phase 1 `5ff33d2`, Phase 2 `0734271`, Phase 3 `a4fa19c`. Ordinary read/write is OpenSearch; settings and operation projection remain on current adapters until their phases.
- Follow ADR-OS-03/04/06/07/09 and existing `JdbcImportantTraceWriter`, `ImportantTraceReadRepositoriesIT`, `ImportantTraceControllerIT`, `QuerySnapshotIT`, `ImportantBackfill`, `ImportantTraceMaintenance` and golden fixture.
- **Document all new production code** in Russian, especially registry state transitions, expiry and children cleanup. No FQDN.
- Replace important ports, not ordinary ports. Test-only important fixture adapters from Phase 3 must be removed once the real writer exists; do not create production ordinary duplicates.

## Task 4.1 — registry and copies

1. Implement `OpenSearchImportantTraceWriter`, `OpenSearchImportantTraceMetadataRepository` and focused ITs. Registry, nested rule matches, important spans/attributes/resources use deterministic IDs and routing; all source fields from ordinary batch are preserved by the existing codec.
2. Compute registry state from current batch + previous realtime registry, not an unrefreshed search of the current batch: `firstReceivedAt=min`, `lastReceivedAt=max`, `hasErrors=OR`. `expiresAt=max` only for genuinely new `(traceId,ruleId)` matches; replay never extends it and changing rule retention is not retroactive.
3. Late spans after ordinary expiry still copy into a live important registry. New important matches use the batch plus previous registry, with exact rule snapshots. A registry in `DELETING` rejects new children and triggers the existing retry/re-read behavior; deletion fencing is checked on writes.
4. Implement matching trace IDs via the same bounded intersection and backfill cursor by trace ID. No unbounded terms/cardinality or materialization of all matching IDs.
5. Test new/already-important trace, late span after ordinary expiry, new/repeated rule, changed retention, multiple rules, DELETING conflict and failure between ordinary and important Bulk followed by replay.

## Task 4.2 — important readers and search

1. Implement `OpenSearchImportantTraceReader`, `OpenSearchImportantTraceSearchRepository` and shared read ITs. Route ordinary→important readers/summaries/links to OpenSearch on both sides.
2. A live registry (`expiresAt > now`, not `DELETING`) is the mandatory visibility filter for every important trace/list/stats/read. Children without live registry, expired or partially deleted children remain invisible; direct reads preserve existing 404 behavior.
3. Search combines registry cursor and attribute cursors with bounded intersection, rule/errors/time filters and current cursor format. Stats without criteria read one registry document per trace; stats with criteria use the full exact stream. No partial responses or approximate counters.
4. Preserve complete important trace assembly/resources and operation importance metadata. If the current JDBC operation projection needs live registry verification, adapt only that boundary now so important-operation API and golden REST do not regress; full projection migration remains Phase 6.
5. Run shared important reader/controller/snapshot tests and full golden `StorageContractIT` against the real OpenSearch important writer, including first/next/empty pages, stats, expired/DELETING and partially deleted children.

## Task 4.3 — cleanup and backfill

1. Implement `OpenSearchImportantTraceMaintenanceRepository`; update `ImportantTraceMaintenance` and `ImportantBackfill` to use OpenSearch registries/ordinary spans. Rules cache may remain on its current adapter until Phase 5.
2. Cleanup selects a small expired registry page by `(expiresAt,traceId)`, CAS-transitions to `DELETING` with a unique/fencing token, deletes attributes/spans/resources by query with `conflicts=fail` and routing, then deletes registry last with the same token. Do not use `conflicts=proceed`, unbounded tasks or hidden failures.
3. Reads exclude expired/DELETING immediately, so children orphaned by a partial failure remain invisible. Every retry is idempotent; a new rule match/write during cleanup cannot resurrect the trace or bypass fencing.
4. Backfill scans live ordinary OpenSearch spans with bounded concurrency and the matching-ID stream, preserving idempotence and current project work-request behavior. It is not a PostgreSQL migration.
5. Test failure after each child family, after children before registry, write/extension during cleanup, repeated cleanup/backfill and shortened ordinary+important retention on a small real dataset. Compose belongs to deployment, not this phase.

## Verification and report

- TDD focused red→green; all new production code documented; no FQDN.
- Run Spotless, `mvn verify -pl tc-ingester,tc-query-api,tc-opensearch -am` and `git diff --check`. Include golden REST and existing settings/operation tests.
- Do not edit plan/STATE/README/KB and do not commit. Write `agent/orchestration/reports/os-phase4.md` with DONE/BLOCKED, files, exact tests, expiry/cleanup/backfill proof and deviations, under ~100 lines.

Return DONE/BLOCKED, changed files, verification and blockers.
