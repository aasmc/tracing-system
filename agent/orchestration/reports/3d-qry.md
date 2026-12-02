# Report 3d-qry — Phase 3 step d (query side): implementations, A-08…A-12 green

**Status:** DONE

## What exists now

All in `tcs-v2/tc-query-api` (package `ru.aasmc.tracing.collector.query`), Russian Javadoc, `-Werror`/Spotless clean:

- `TraceAssemblerImpl` — spans via `TraceReader` (limit+1 → truncation), summary via `TraceSummaryRepository` (whole trace even when the view is truncated), resources deduplicated by hash; JSON columns → typed views via `AttributeViews` (string/bool/int-as-string/double/array/kvlist/bytes/empty; `NaN`-strings read back as `string`), events/links incl. `""`-tracestate → `null`.
- `AttributeSearchImpl` — `parseCriteria` (dedup, window clamp + warnings, limit clamp, `NO_CRITERIA`/`TOO_MANY_CRITERIA`/`INVALID_TIME_RANGE`/`INVALID_CURSOR`), `search` (both repository overloads, `limit+1` next-page detection, summaries in one grouped query, expired-trace skip), `attributeKeys` via `AttributeKeysCache` (TTL cache on the `Clock` bean, shared with `definitions()`).
- `Cursor` — base64url of `<epochMicros>:<traceIdHex>`; any undecodable input → `INVALID_CURSOR`.
- `BusinessOperationServiceImpl` — domain `OperationLinker` over `TraceAttributeLinks`; views with summaries ordered by start, linking values, `hasErrors`, truncation flags; `definitions()` with `seenInWindow`.
- `QueryTransactions` — read-only transaction per read with `set_config('statement_timeout', …, true)`; SQLSTATE `57014` (walked through the cause chain) → `QueryTimeoutException`.
- Config: `RetentionSettings` binds `tcs.retention.window` (yaml default 1h); `BusinessOperationProperties` now binds a raw nested `Definition` record normalizing null description/keys → empty before domain validation (A-11 failures carry the validation message); `QueryApiApplication` gained a `Clock` bean.
- Wiring: `PersistenceAdaptersConfiguration` `@Import`s the five read adapters explicitly (package scanning would pick up `PersistenceTestApplication` from the persistence test-jar); write adapters (`JdbcSpanBatchWriter`, `JdbcPartitionRepository`) are imported by the test datasource config for fixtures. `StubServices` deleted.
- Roles: `TestRoles`/`RoleSwitchingDataSource` from tc-test-infra adopted — `QueryApiIT` imports `QueryApiTestDataSourceConfiguration` (role-switching datasource), service connection off via `application-it.yaml`; fixtures run `asIngester`, service calls `asQuery`; A-12's lock holder runs as superuser.
- `pom.xml`: JaCoCo `check` gate (line 0.85 / branch 0.75) as in tc-persistence.
- Docs: "Deviation (Phase 3)" note added to `03-low-level-design.md` §4.4 (the `empty` attribute type, `set_config` timeout mechanism, query-side `tcs.retention.window`, nullable `BusinessOperationView.start/end`).

## Verification

- Command: `cd tcs-v2 && mvn verify -pl tc-query-api -am`
- Result: **BUILD SUCCESS**. Module: 35 tests green — A-08 `TraceAssemblerIT` 3, A-09 `AttributeSearchIT` 13, A-10 `BusinessOperationServiceIT` 7, A-11 `BusinessOperationPropertiesIT` 5, A-12 `QueryTimeoutIT` 1, `QueryPropertiesIT` 5, `QueryApiApplicationIT` 1. Lower layers green (tc-domain 145, tc-test-infra 12, tc-persistence 32).
- **Coverage: line 453/463 = 97.8 %, branch 114/136 = 83.8 %** (gate 85/75 met).

## Deviations from the brief / design

- One A-10 assertion corrected, not weakened: the truncated hub operation keeps the 3 smallest trace ids (still asserted as a set) but the view orders traces by start time per the documented contract, so the order assertion became "sorted by start" instead of "sorted by id".
- Coverage-driven test additions (all strengthen, none weaken): `QueryPropertiesIT` (properties validation, A-11 pattern), an attribute-keys cache-TTL test, base64-but-invalid cursor variants, hand-built `SearchCriteria` invariant guards, and A-08's trace extended with kvlist/bytes/empty/mixed-array attributes.

## Follow-ups for the orchestrator

- Remaining uncovered branches are dead paths (Jackson never yields `Float`/`BigDecimal`, switch defaults) and the non-`57014` `DataAccessException` rethrow in `QueryTransactions`.
- tc-ingester untouched; no interference observed in `-am` builds.
- Suggested next packet: Phase 3 gate (3e) or Phase 5 REST adapter for tc-query-api.
