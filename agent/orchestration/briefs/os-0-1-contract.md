# Brief OS-0.1 — PostgreSQL golden storage/API contract

## Goal

Implement Task 0.1 of `agent/design-v2/11-opensearch-migration-plan.md` before any OpenSearch production adapter. Freeze the accepted PostgreSQL behavior in one versioned golden dataset and exact storage/REST assertions so the later OpenSearch adapters cannot silently change public semantics. This is contract-first work against the existing backend, not a backend migration and not new production storage code.

## Required reading and known paths

- Plan Task 0.1 and preserved contracts §2.1–§2.2 in `agent/design-v2/11-opensearch-migration-plan.md`.
- TDD/DoD: `agent/design-v2/09-implementation-plan.md` §0.1, §0.3–§0.4.
- Mandatory conventions: `agent/orchestration/CONVENTIONS.md` and `CLAUDE.md`.
- Existing HTTP test pattern: `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/SearchControllerIT.java` and `QueryApiIT.java`.
- Existing persistence contracts: `AttributeSearchRepositoryIT.java`, actual projection test `JdbcOperationProjectionRepositoryIT.java` (the plan path was corrected), `SettingsRepositoriesIT.java`, `ImportantTraceReadRepositoriesIT.java`, `JdbcAnalyticsRepositoryIT.java`.
- Public endpoints: `tcs-v2/tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml`.
- Existing builders: `IngestBatchBuilder`, `IdpScenario`, `IdpLoginFixture`, `TestPartitions`, `TestIds`, `MutableClock`.

## Scope

1. Create `StorageContractIT` under the query test package and versioned resources `storage-contract/golden-dataset.json` plus `storage-contract/expected/`. Make the fixture self-describing and deterministic; do not generate expected files from the response under test. Expected JSON must contain the exact meaningful fields, nulls, ordering, cursor semantics and timestamps required by the existing OpenAPI, not merely status 200.
2. The golden scenario must cover a split trace, replay/idempotency, searchable value types, AND criteria on different spans, equal microsecond starts, unsigned/trace/span ID ordering, late spans, expiry, merge of two operations and multi-value groups. Reuse existing domain/test builders where this reduces duplication; parse the versioned fixture rather than maintaining a second unrelated scenario.
3. Cover every public `/api/v2` endpoint in the OpenAPI, including trace/span reads, ordinary and important search first/next/empty pages, attribute keys/values, operation definitions/details, analytics options/widgets/results, important rules/stats/operations and settings reads. Cover settings optimistic-version errors, `dataAsOf`, group overflow and absent resources. Existing focused tests may remain; the new contract must be independently sufficient as a golden API check.
4. Strengthen `AttributeSearchRepositoryIT` and `JdbcOperationProjectionRepositoryIT` only where the golden scenario exposes missing repository-level proof. Do not replace their existing PostgreSQL-specific EXPLAIN/transaction assertions with generic claims.
5. Add reproducible negative contract coverage for unavailable storage, query timeout and replay after partial write using existing real PostgreSQL facilities. For future OpenSearch-only partial shard failure, add a documented contract case in the fixture/expected model if it cannot be executed against PostgreSQL; do not fake a PostgreSQL shard failure or add an OpenSearch adapter in this task. Record the exact executable/deferred boundary in the report so Phase 0 acceptance can require the real shard test in Task 0.2/3.1.
6. Use `MutableClock` for expiry and unique test data for isolation. No MockitoBean/SpyBean, sleeps, test-order dependency, direct JDBC outside the existing conventions, or production REST/DTO changes. If the baseline exposes a real defect, report it before changing behavior; do not silently bless a changed API.
7. Preserve the running default Compose demo and its volumes. Testcontainers tests may use the existing singleton infrastructure. Do not touch `agent/design-v2/11-opensearch-migration-plan.md`, `STATE.md`, root/demo documentation or knowledge base.

## Verification

- Run focused new tests first, then exactly `mvn verify -pl tc-persistence,tc-query-api -am` from `tcs-v2`.
- Run `mvn spotless:apply` on affected modules before final verify; compiler `-Werror`, JaCoCo and all existing tests must remain green.
- Check `git diff --check`. Do not commit, mark plan checkboxes, update STATE, or create a knowledge-base entry.
- Write a concise report to `agent/orchestration/reports/os-0-1-contract.md`: DONE/BLOCKED, files, fixture/version model, endpoint checklist, red/green evidence, exact Maven results/test counts, any deferred OpenSearch-only negative cases and deviations.

Return DONE/BLOCKED, changed files, test results and blockers only; keep the report under roughly 80 lines.
