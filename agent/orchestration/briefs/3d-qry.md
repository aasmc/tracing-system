# Brief 3d-qry — Phase 3 step d (query side): implementations, A-08…A-12 green

## Goal

`TraceAssembler`, `AttributeSearch`, `BusinessOperationService` and the `Cursor` codec are implemented; A-08…A-12 all pass; the grant model is exercised (`tc_query` role); the stubs are gone.

## Scope

- Implement in `tcs-v2/tc-query-api`:
  - `TraceAssembler` — assemble `TraceView` from `TraceReader` + `TraceSummaryRepository`; truncation at `max-spans-per-trace` per your A-08 contract.
  - `AttributeSearch` — `parseCriteria` (clamping with warnings, dedup, limits, error codes), `search` over `AttributeSearchRepository` (first-page/next-page overloads), `attributeKeys` over `AttributeKeyRepository` with the configured cache TTL (check 03 §4 for the keys-cache requirement; if it is Phase 5 scope, note it and keep the pass-through).
  - `Cursor` — opaque `encode`/`parse` round trip; tampered input → `INVALID_CURSOR`.
  - `BusinessOperationService` — definitions with `seenInWindow`, operation by value and by trace via `OperationLinker` over `TraceAttributeLinks`; truncation flags; error codes per A-10.
- **Role model**: switch the query ITs to run as `tc_query` — `TestRoles`/`RoleSwitchingDataSource` are now in `tc-test-infra` main (`ru.aasmc.tracing.testinfra`); mirror how tc-persistence ITs wire them (fixtures that write switch to `asIngester`, reads run as query). Update `QueryApiIT`.
- **Production wiring**: replace `PersistenceAdaptersTestConfiguration` usage with proper production component scanning (base packages on the application or an explicit configuration) so the app context and the test context share one wiring; then delete `StubServices`.
- **Config**: bind `tcs.retention.window` on the query side (your A-09 deviation pinned it); normalize `BusinessOperationProperties` null → empty for keys/description so A-11 failures carry the validation message, not an NPE (your own follow-up).
- **Coverage gate**: add the same `jacoco:check` execution (line 0.85 / branch 0.75, verify phase) to `tc-query-api/pom.xml` as tc-persistence has.
- **Docs**: if any contract you implement differs from 03 §4, write a "Deviation (Phase 3)" note into the doc and list it in the report.

## Contracts

- Your red tests A-08…A-12 are the contract — do not weaken assertions to pass; if a test contradicts 03/05, report instead.
- `agent/design-v2/03-low-level-design.md` §4, `05-domain-model.md` §4 (`OperationLinker`, `WalkLimits`).

## Rules

- `CONVENTIONS.md`, `CLAUDE.md` (Russian Javadoc/comments, self-contained). `mvn spotless:apply`.
- Verify: `cd tcs-v2 && mvn verify -pl tc-query-api -am` green incl. the new coverage gate. Another agent works in tc-ingester concurrently — do not touch it, and if your build fails inside tc-ingester sources, re-run; report persistent interference instead of fixing their module.

## Report

Write `agent/orchestration/reports/3d-qry.md` per the template, return verbatim. Include coverage numbers. Cap: ~50 lines.
