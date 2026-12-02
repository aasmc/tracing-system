# Report 3c-qry — Phase 3 step c (query side): red tests A-08…A-12

**Status:** DONE

## What exists now

All in `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/` (Russian comments, `given_when_then`, plain `@DisplayName`):

- `QueryApiIT` — now imports `PersistenceAdaptersTestConfiguration` (component-scans the `@Repository` JDBC adapters so fixtures write through the real `SpanBatchWriter`/`PartitionRepository`) and `StubServices` (stub beans for the three 3a services, every method throws UOE, marked "УДАЛИТЬ в шаге d"); re-exports `properties` for per-class limits.
- `TestTraces` — unique trace/span ids per test (T8; containers are reused across JVM runs).
- `TraceAssemblerIT` (A-08, `max-spans-per-trace=2`), `AttributeSearchIT` (A-09, `tcs.retention.window=1h`), `BusinessOperationServiceIT` (A-10, `max-traces=3` + 4 definitions), `BusinessOperationPropertiesIT` (A-11), `QueryTimeoutIT` (A-12, `statement-timeout=500ms`).
- `pom.xml`: test-jar deps on tc-domain and tc-persistence test models.

## Verification

- Command: `cd tcs-v2 && mvn verify -pl tc-query-api -am`
- Result: **BUILD FAILURE** as intended — module: 28 tests, 6 green, 22 red. Lower layers green (tc-domain 145, tc-test-infra 12, tc-persistence 32).
- Red reasons, per class (every red test fails on stub `UnsupportedOperationException` — never a compile error or a passing assertion):
  - `TraceAssemblerIT` — 3 red: full view and truncation error with UOE; not-found fails its `QueryViolationException` assertion because the stub throws UOE.
  - `AttributeSearchIT` — 11 red: 7 UOE errors (defaults, both clampings, dedup, cursor round trip, 3-page flow, empty page); 4 assertion failures receiving UOE (NO_CRITERIA, TOO_MANY_CRITERIA, INVALID_TIME_RANGE, INVALID_CURSOR).
  - `BusinessOperationServiceIT` — 7 UOE errors (from value, from trace/multiple definitions, unrelated trace, hub truncation, error codes, empty operation, definitions/seenInWindow).
  - `BusinessOperationPropertiesIT` — **green on arrival (5/5)**: the validation shipped in 3a (compact constructors); the valid-config control test proves the assertions bite. Not "accidentally passing" — it pins already-implemented behaviour.
  - `QueryTimeoutIT` — 1 UOE error; the step-d path is deterministic: a probe transaction holds `ACCESS EXCLUSIVE` locks on `tc.span`/`tc.trace_attribute`, so the search blocks past the 500 ms timeout — no test-thread sleeps.

## Deviations from the brief / design

- **`RoleSwitchingDataSource`/`TestRoles` live in tc-persistence test sources** (not the test-jar, not tc-test-infra) — per the brief they were *not* copied; query-api ITs run as the container superuser via the default service connection. If the `tc_query` role model should be exercised here, those two classes need exporting (tc-test-infra or the persistence test-jar).
- A-11 uses `ApplicationContextRunner` (a start-up failure cannot run inside a running context); named `*IT` so failsafe picks it up.
- Seeding mirrors the IdpScenario shape (session/code linking, T1→T2→T3) but with per-test unique ids/values — IdpScenario's fixed ids/values would collide with the ingester's concurrent tests in the shared reused container (T8).
- A-09 pins `tcs.retention.window=1h` as the query-side clamping property (per-class property; step d must bind it — resolves the 3a follow-up).

## Follow-ups for the orchestrator

- Step d must bind `tcs.retention.window` on the query side and decide the production wiring that replaces `PersistenceAdaptersTestConfiguration` (e.g. scan base packages) before deleting `StubServices`.
- A-11 finding: a definition without `keys` (or `description`) fails start-up with an NPE from the domain record's null-check, not the IAE validation message — consider normalizing null → empty in `BusinessOperationProperties` in step d/e.
- Suggested next packet: 3d-qry implementations to turn A-08…A-12 green.
