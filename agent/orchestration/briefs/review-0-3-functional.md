# Functional corrections after independent review of Phases 0–3

## Goal

Fix every finding in `agent/orchestration/reports/review-0-3-independent.md` with regression tests. No Phase 4 work. Preserve the concurrent convention corrections already present in the working tree.

## Required changes

1. **Timeouts below PostgreSQL's 1 ms resolution.** Reject `tcs.query.statement-timeout` and `tcs.retention.drop-lock-timeout` when positive but `toMillis() < 1`; zero/negative values remain invalid. Add startup-binding tests for `500us` in query properties and ingester properties (ApplicationContextRunner is acceptable for startup failure). Keep ordinary 1 ms+ values valid.
2. **Microsecond partition widths.** In both `JdbcPartitionRepository` and `SchemaMigratorApplication`, convert a positive `Duration` to seconds as `getSeconds() + getNano() / 1_000_000_000.0`; never use `toMillis()` for these intervals. In `tc.ensure_partitions`, include six-digit microseconds (`US`) in the partition-name timestamp so subsecond grid points cannot collide. Update hard-coded test partition names to the actual convention. Add real integration coverage for widths `500ms` and `1500us`, asserting exact bounds and successful idempotent re-run. Cover migrator startup with a tiny window/ahead and `500ms` width so the test creates only a few partitions.
3. **Stable pagination under late spans.** Replace mutable `(min(start_time), trace_id)` keyset ordering with immutable `trace_id DESC`. `SearchCursor` and application `Cursor` contain only `TraceId`; cursor encoding is base64url of the 32-hex trace id. Remove now-unused `matchedAt` from `TraceMatch` and SQL rather than retaining dead data. `FIRST_PAGE` orders by `trace_id DESC`; `NEXT_PAGE` uses `trace_id < :cursorTraceId` and the same order. Add a test that returns A on page one, inserts a new earlier matching span of A, then reads page two and proves A is absent and B is present; also cover a late span changing a not-yet-returned trace's would-be aggregate. Update `03-low-level-design.md`, `04-storage-design.md`, `06-use-cases.md`, `07-sequence-diagrams.md` with a concise deviation: stable id order is intentional because matching-span aggregates mutate under late arrivals.
4. **Tracing must never break the business method.** In `TraceAttributeInterceptor.CompiledAttribute.applyTo`, include SpEL evaluation, typed conversion/`toString()` and searchable-key registration in the protected path. Log a failure and continue remaining attributes. Add a test with a returned object whose `toString()` throws; assert the original result is returned and a later attribute is still applied.
5. **Unambiguous nested values.** Keep top-level attribute maps as plain JSON objects. Encode every `KeyValueListValue` as `{"$kvlist":{...}}`; keep bytes as `{"$bytes":"<base64>"}`. Update `AttributeViews` to decode both tags recursively in arrays and nested maps. A user kvlist with a sole `$bytes` or `$kvlist` key must round-trip as kvlist, never bytes or an accidentally unwrapped value. Add round-trip tests for those cases and update existing JSON expectations/storage docs.
6. **Limit overflow.** Require `maxSpansPerTrace < Integer.MAX_VALUE` and `maxPageSize < Integer.MAX_VALUE` in `QueryProperties`; add binding tests for the rejected boundary and a valid `Integer.MAX_VALUE - 1` control. Existing `limit + 1` then remains safe.

## Additional cleanup from the interrupted convention packet

- `JdbcProbe` currently contains newly written English Javadoc/comments: translate them to Russian. `spanCount()` must not implicitly unbox nullable `queryForObject`; use `Objects.requireNonNull` with an English message.
- Sweep all newly changed files for Russian comments/Javadoc, text blocks, constructor injection and named parameters. Do not weaken tests to make them pass.

## Verification

- Write and run each regression test red before the corresponding implementation; record the red reason briefly.
- Run focused module tests, `mvn spotless:apply`, then full `cd tcs-v2 && mvn verify` with all coverage gates.
- Update `agent/orchestration/reports/review-0-3.md` with a functional-fix section, exact test result and unresolved items. Return the report verbatim. Do not commit.