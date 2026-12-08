# Brief OS Phase 7 — single-node deployment and functional acceptance (MVP)

## Goal

Implement Tasks 7.1–7.2 of `agent/design-v2/11-opensearch-migration-plan.md` in the user-defined MVP scope: a fresh single-node OpenSearch Compose deployment and functional demo acceptance. One primary shard and zero replicas per index. No load benchmarks, multi-node/HA/sharding, production sizing or two-hour tests. Main goal is application logic and working UI/API.

## Baseline and constraints

- Phase 0 `adf77a5`, Phase 1 `5ff33d2`, Phase 2 `0734271`, Phase 3 `a4fa19c`, Phase 4 `0142262`, Phase 5 `6404fbe`, Phase 6 `f7fcd25`. All functional repositories are OpenSearch; remaining JDBC is infrastructure/legacy.
- Current interactive PostgreSQL demo is stopped; its volumes are preserved and are never read by the new implementation. Start with new empty OpenSearch indices and recreate demo settings through the existing admin API.
- **Document all new production/config code** with Russian comments where non-obvious. No FQDN. Production `tc-opensearch` remains free of Spring JDBC.
- Do not run heavy load, profile-M, node-loss, snapshot-restore or production-HA checks. These are explicitly deferred and must not be reported as passed.

## Task 7.1 — Compose deployment

1. Add `opensearchproject/opensearch:3.10.1` as one bounded container with healthcheck, persistent empty volume and `deploy/opensearch/opensearch.yml`. Single-node discovery, one shard/zero replicas through existing templates, test/demo-only disabled security with clear comments. Add `deploy/opensearch/security/roles.yml` only as a documented future least-privilege example; do not pretend demo RBAC is production TLS.
2. Add `tc-opensearch-migrator` using the existing JVM Dockerfile pattern. Provisioning runs successfully before ingester/query starts and is repeatable. Services use explicit `tcs.opensearch.uris=http://opensearch:9200` and the test-only insecure client mode; no hardcoded production secrets/trust-all.
3. Remove PostgreSQL and the old migrator from the new deployment dependencies. Necessary removal of remaining runtime DataSource/JDBC wiring is allowed and required for an actually DB-independent start; full deletion of legacy modules/dependencies is completed in Phase 8. Do not retain PostgreSQL merely for test fixtures.
4. Update `start-demo.sh`, `deploy/demo/analytics/docker-compose.analytics.yml`, `deploy/demo/retention/docker-compose.retention.yml` and `docker-compose.important-retention.yml` for OpenSearch provisioning/health and existing shortened-retention settings. Keep existing UI/Keycloak/business-service/load behavior and `.env.local` overrides.
5. Update `deploy/demo/verify/live_smoke.py` and related helpers to use OpenSearch for independent counts, DLQ/recovery, important/retention and secret scans. Replace the PostgreSQL pause/recovery drill with a small OpenSearch unavailable/recovery drill; do not weaken expected at-least-once behavior. No SQL assertions in OpenSearch live evidence.
6. Validate `docker compose config`, shell syntax and Python contract tests. Do not delete old PostgreSQL volumes or read/migrate their data.

## Task 7.2 — functional acceptance

1. Add `deploy/opensearch/verify/check-acceptance.sh` containing only bounded functional checks: full reactor verify, UI unit/typecheck/build, Python tests, real start-demo, workflow/analytics/important retention and resource cleanup as appropriate. Do not add benchmark or snapshot-restore steps; create no misleading restore-drill script.
2. Run full `mvn verify`, UI unit/typecheck/build and Python tests. Exercise real `./start-demo.sh` from empty OpenSearch indices with existing small load generator; verify healthy services, demo settings, operation projection and nonzero analytics/important data.
3. Run the real workflow, analytics and shortened important-retention checks with Keycloak/Chromium where supported. Confirm direct trace/operation, AND search, important successful/error traces, ordinary expiry and important expiry. Keep the final interactive stack running only if all checks pass; isolated runners must clean up their own resources.
4. Save concise raw evidence under `/tmp/tcs-os-mvp-*` and `agent/orchestration/reports/opensearch-implementation-acceptance.md`: exact commands/results, UI/API checks, any remaining JDBC runtime paths and explicit deferred HA/performance/restore limitations.
5. Do not edit plan/STATE/README/KB and do not commit. Report DONE/BLOCKED with changed files, exact tests and any blocker.

Return DONE/BLOCKED, changed files, verification and blockers.
