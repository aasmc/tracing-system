# Independent re-review — OpenSearch Phase 3 MVP

**Verdict: APPROVE**  
**Risk: LOW**

The snapshot-consistency finding is resolved. No new PIT lifecycle, FQDN, fixture, or regression issues were found in the actual diff.

## Resolution

### Shared PIT for analytics and business-operation views — fixed

**Locations:** `AnalyticsService.java:59-74`, `:90-127`; `OpenSearchAnalyticsRepository.java:64-340`; `BusinessOperationServiceImpl.java:90-165`.

`AnalyticsService.aggregate` now opens `tc-attribute-read-v1` and `tc-span-read-v1` once and passes that session through scalar, grouped, `matching`, `errorIds`, `groupValues`, and matched-operation calls. Repository helpers no longer open independent PITs when invoked by the response service. Public repository entry points retain separate-session overloads for other callers without changing the fixed service path.

`BusinessOperationServiceImpl.operation` and `operationsOf` likewise pass one session through ordinary summaries and ordinary linking values. Important summaries/links remain on their existing JDBC adapters. The session is closed through try-with-resources on success and error paths, including the early empty-operation return.

This is a service-level session fix, not a global transaction/backend switch. Existing strict response checks, partial-shard rejection, exact totals, and `finally` PIT deletion remain intact.

## Concurrency evidence

`OpenSearchSnapshotIT` now exercises real mutations at the precise point where the old implementation could split snapshots:

- a write between error and group-value reads does not add `beta` to the analytics response;
- a write between summary and linking-value reads changes neither the original span count nor the original links;
- `getAllPits()` is empty after both responses.

`MutatingOpenSearchClient` triggers the mutation only on value requests without `end_time`, so the assertions genuinely distinguish one snapshot from a later one rather than merely repeating static fixtures.

## Remaining verified boundaries

- No routing is serialized into PIT searches; realtime routing remains intact.
- `terminated_early` is accepted only for composite pages with `after_key` and complete shards/exact totals. Failed or skipped/incomplete shards are still rejected.
- Criteria and summaries, trace spans and summaries, and resources preserve their established behavior; deterministic realtime resource GET remains outside PIT.
- Span-family `_index` filtering, exact source timestamps, bounded composite intersection, autocomplete overflow detection, and unchanged golden JSON are preserved.
- The important fixture adapter remains test-only. Analytics/requeue decorators do not replace Task 6 or introduce production dual write.
- No new inline FQDN violations or weakening of existing JDBC tests was found.

## Independent verification

Ran without load:

```text
mvn verify -pl tc-query-api,tc-opensearch -am \
  -Dit.test=OpenSearchSnapshotIT,StorageContractIT \
  -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false
```

Result: **BUILD SUCCESS** — `OpenSearchSnapshotIT` 2/2 and `StorageContractIT` 5/5, **7/7 tests** with zero failures/errors/skips. `git diff --check 0734271 --` is clean. No code, plan or STATE was modified and no commit was created.
