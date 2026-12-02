# Brief 3c-qry — Phase 3 step c (query side): red tests A-08…A-12

## Goal

The query-api application tests A-08…A-12 exist, compile, and **fail for the right reason** (stub `UnsupportedOperationException` or missing bean — never a compile error or an accidentally passing assertion).

## Scope

- Module: `tcs-v2/tc-query-api`, tests named `*IT`, full-context `@SpringBootTest` via a new `@QueryApiIT` meta-annotation (module variant of `@TcIntegrationTest` from tc-test-infra, mirroring `@PersistenceIT` in tc-persistence — look at it for the pattern, including the `SET ROLE tc_query` approach via `RoleSwitchingDataSource`/`TestRoles` if those are exported by tc-test-infra; if they live in tc-persistence test sources, report it instead of copying).
- Tests (plan §5.3):
  - **A-08 `TraceAssemblerIT`** — `TraceView` for the IdP T2 scenario incl. resources, typed attributes, events, links; trace not found; truncation at the configured span limit.
  - **A-09 `AttributeSearchIT`** — criteria parsing (incl. clamping with warning entries), cursor round trip (`encode`/`parse`), page limits, `NO_CRITERIA` / `TOO_MANY_CRITERIA`.
  - **A-10 `BusinessOperationServiceIT`** — IdP operation resolved from a value and from a trace; operations of a trace across several definitions; truncation flags; unknown definition / foreign key errors.
  - **A-11 `BusinessOperationPropertiesIT`** — invalid definitions fail context start-up (duplicate names, empty keys, duplicate keys). Note: context-failure tests need a distinct context — check how the design expects this (a separate properties class per failure case via `ApplicationContextRunner` is acceptable if a full-context IT cannot express it; T1 prefers full-context but a start-up failure cannot run inside a running context — decide and document).
  - **A-12 `QueryTimeoutIT`** — a query exceeding the statement timeout maps to `QueryTimeoutException` (use a small `statement-timeout` via per-class properties and a query that cannot finish in time, e.g. `pg_sleep` through a test-only path or a deliberately tiny timeout on a real search — keep it deterministic, no sleeps of the test thread itself).
- Seeding: write test data through the real Phase-2 writer (`SpanBatchWriter` bean) + `IngestBatchBuilder` from the tc-persistence test-jar, with `IdpScenario` values; partitions via `TestPartitions`. Unique data per test (`TestIds`, T8).
- Stubs: your 3a-qry service interfaces need stub beans throwing `UnsupportedOperationException` for the context to start — one `StubServices` config, clearly marked for deletion in step d.
- Out of scope: production implementations (step d), REST layer (Phase 5).

## Contracts

- `agent/design-v2/09-implementation-plan.md` §5.3 — the behaviour column per id is the contract.
- `agent/design-v2/03-low-level-design.md` §4 — expected `TraceView` content, clamping rules, cursor semantics, limits and error codes.
- `IdpScenario` (tc-domain test-jar) for T1/T2/T3; your own 3a-qry API types.

## Rules

- T1–T13 (plan §0.3); `CONVENTIONS.md`; `CLAUDE.md` (Russian comments, `given_when_then`, plain `@DisplayName`).
- `mvn spotless:apply`; verify: `cd tcs-v2 && mvn verify -pl tc-query-api -am` — expected BUILD FAILURE from the red tests; capture the per-class red reason.

## Report

Write `agent/orchestration/reports/3c-qry.md` per the template, return verbatim. One line per test class with its red reason. Cap: ~50 lines.
