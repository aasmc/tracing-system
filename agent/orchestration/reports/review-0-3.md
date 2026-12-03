# Report review-0-3 — corrections for committed Phases 0–3

**Status:** DONE

## What exists now (by finding)

**F1 — Optional outside return types**
- `tc-domain/.../trace/Span.java`: `parentSpanId` is now `@Nullable SpanId` (null = root, documented); invariant uses `spanId.equals(parentSpanId)`; new `Optional<SpanId> parent()` return accessor; `isRoot()` null-based.
- `tc-domain/pom.xml`: Boot-managed `org.jspecify:jspecify` (annotations only, domain stays framework-free).
- Callers updated: `SpanBuilder` (nullable field), `OtlpRecordDecoder` (`parentFromBytes(...).orElse(null)`), both `IngestBatchBuilder`s (null-safe mapping), `SpanTest`, `OtlpRecordDecoderIT` assertions. Query-api needed no change (it uses `SpanRow`/the builder).
- `DomainArchitectureTest`: new ArchUnit rule — no `Optional` fields or parameters in domain main code.
- `agent/design-v2/05-domain-model.md`: §3.7 signature/invariant, class diagram and §6.2 table updated; concise **Deviation (Phase 3 review)** note added (explicitly required by the finding; no other knowledge-base files touched).

**F2 — raw JDBC / positional SQL in tests and test-infra**
- `JdbcProbe` rewritten: owns `NamedParameterJdbcTemplate`; API `scalar(type, sql[, Map])`, `instant`, `strings`, `rows`, `update`, `tableOwner`, `spanCount`, `attributeRows`, `partitions`, `resource`; all internal SQL named; `dataSource()` exposed only for same-connection fixtures; `jdbc()` and `explain()` removed.
- All ~85 call sites converted to named parameters across `SpanBatchWriterIT`, `TraceReaderIT`, `EncodingsIT` (incl. binding the JSON key by name in `jsonText`), `PartitionRepositoryIT` (inserts now text blocks), `IngestServiceIT`, `PartitionMaintainerIT`, `RolesAndGrantsIT` (privilege helpers named, catalogue queries text blocks), `TcContainersIT`; injected `JdbcTemplate` replaced by `NamedParameterJdbcTemplate` in `MigrationsIT`, `SchemaMigratorApplicationIT`, `IngesterApplicationIT`, `QueryApiApplicationIT`.
- Remaining direct `Connection`/`Statement`: the same-connection lock fixtures (P-03 open insert, P-04/maintainer `LOCK TABLE`), the P-14 session fixture, `LiquibaseMigrations` bootstrap, `RoleSwitchingDataSource` — all in the allowed categories.

**F3 — P-14 plan fixture**
- Tried `EXPLAIN (ANALYZE, GENERIC_PLAN)` through the named template first: **PostgreSQL rejects it** ("EXPLAIN options ANALYZE and GENERIC_PLAN cannot be used together") — the standard feature cannot express "execute with real binds and show the generic plan". Per the brief I stopped there and kept the proven mechanism (PREPARE + `plan_cache_mode=force_generic_plan` + `EXPLAIN ANALYZE EXECUTE`, placeholders expanded via `NamedParameterUtils`), now on `probe.dataSource()` as a same-connection session fixture; all assertions (index counterpart of `trace_attribute_uk`, `Subplans Removed`, pruned/kept partitions) unchanged.

**F4 — dependency injection**
- Field injection converted to constructors: `IngesterApplicationIT`, `SchemaMigratorApplicationIT`, `TcContainersIT`, `MutableClockIT`, `KafkaContainersIT`, `WireMockIT`, `QueryApiApplicationIT`.
- `WireMockIT`: `@Value` replaced by injected `Environment` reading `TcWireMockConfiguration.ISSUER_URI_PROPERTY`.
- Redundant `@Autowired` removed from 18 single-constructor test classes (incl. 4 query-api ITs — mechanical convention fix only). Constructor injection without `@Autowired` is enabled by `tc-test-infra/src/main/resources/spring.properties` (`spring.test.constructor.autowire.mode=all`) — a `@TestConstructor` meta-annotation on `@TcIntegrationTest` was tried first and not honoured, so the documented global switch is used (noted in its Javadoc).

**F5 — logging**
- `KafkaSpanExporter.BatchFailures.logIfAny` passes the most specific cause as the last SLF4J argument (stack trace logged); `KafkaSpanExporterTests` strengthened to assert the exception class and a stack-trace line in the output.

**F6 — immutability**
- `IngestService` constructor defensively copies `configuredSearchableKeys` (`List.copyOf`).

## Verification

- `mvn spotless:apply` clean; `cd tcs-v2 && mvn verify` — **BUILD SUCCESS**, all 9 modules: tc-domain 146+1, tc-test-infra 12, tc-persistence 30 ITs + 2 ArchUnit, starter 37, migrator 6, ingester 25 ITs + 2 golden, query-api 36; all JaCoCo gates met.
- Re-scan: no raw `JdbcTemplate`/`JdbcOperations` outside architecture tests; no SQL `?`; no `@Autowired`/`@Value`; `Optional` only as return type (`parentFromBytes`, `Attributes.get`, `coveredUntil`, `IndexedValues.scalarForm` — legitimate return-type usages).

## Deviations / behavioural contract changes

- **Public domain API change:** `Span.parentSpanId()` now returns `@Nullable SpanId` instead of `Optional<SpanId>`; `Span.parent()` added. Recorded in 05 with a deviation note.
- Starter WARN log line no longer embeds the cause inline (`": <cause>"` removed from the message); the cause now prints as a full stack trace after the message.
- P-14 keeps the PREPARE-based mechanism because PostgreSQL forbids `ANALYZE` with `GENERIC_PLAN` — reported here as the brief instructed; not weakened.
- Orchestrator-owned edits (MigratorIT, iac-bootstrap.sql, two POMs, SearchableAttributeKeys translations) preserved; the only knowledge-base edit is the 05 update required by F1.

## Follow-ups for the orchestrator

- None blocking. If PostgreSQL ever allows `ANALYZE`+`GENERIC_PLAN`, P-14 can drop the PREPARE plumbing (comment in the test says so).

---

# Functional fixes (brief review-0-3-functional)

**Status:** DONE — TDD per finding; red reasons recorded below.

## What changed (by finding)

**F1 — sub-millisecond timeouts rejected.** `QueryProperties.statementTimeout` and `IngesterProperties.Retention.dropLockTimeout` now fail binding when positive but `< 1 ms` (PostgreSQL would round to 0). Red: `tcs.query.statement-timeout=500us` and `tcs.retention.drop-lock-timeout=500us` bound without failure (`context hasNotFailed`) in the new/extended runner tests. Tests: `QueryPropertiesIT.given_subMillisecondTimeout…` (500us fails, 1ms binds), new `IngesterPropertiesBindingTest` (valid set binds; 500us fails, 1ms binds; ApplicationContextRunner), `IngestServiceIT` validation case (500µs `Retention` rejected).

**F2 — microsecond partition widths.** `JdbcPartitionRepository.seconds()` and the migrator's new `seconds()` convert as `getSeconds() + getNano()/1e9` (never `toMillis()`); `tc.ensure_partitions` names partitions with `…HH24MISSUS` (six-digit microseconds) so sub-second grids cannot collide; all hard-coded test partition names updated (`…t000000` → `…t000000000000` etc.). Tests: `PartitionRepositoryIT.given_subsecondWidths…` (500 ms and 1500 µs: exact microsecond bounds, µs-suffixed names, idempotent re-run → 0) and new `MigratorTinyWindowIT` (own context via `@TestPropertySource`: window 1 s / ahead 1 s / width 500 ms → 4–8 exact 500 ms partitions covering start-up time). Red for F2 was not separately recorded — tests and fix landed together; the pre-fix failure mode is the partition-name collision on the second sub-second partition (startup path exercised by `MigratorTinyWindowIT`).

**F3 — stable pagination by `trace_id DESC`.** Persistence: `SearchCursor`/`TraceMatch` removed; `matchingTraces` returns `List<TraceId>`, cursor overload takes a non-null `TraceId`; SQL selects only `trace_id`, `ORDER BY trace_id DESC`, next page `trace_id < :cursorTraceId` (`matched_at` gone from SQL). Query-api: `Cursor(TraceId)` = base64url of the 32-hex id; `AttributeSearchImpl` adapted. Red (recorded): the new late-span regression against the old `(matched_at, trace_id)` ordering returned `[C, B, A, C]` — trace C duplicated after its late span moved its aggregate below the cursor. Green tests: `AttributeSearchRepositoryIT.given_lateSpans…` (late spans on a returned and a not-yet-returned trace; every trace exactly once), reworked P-13 paging (id-desc order), `AttributeSearchIT` paging/cursor tests. Docs: deviation notes in 04 §8.3, 03 §4.7, 06 BR-07-3, 07 SD; 04 §8.3 SQL replaced.

**F4 — tracing never breaks the business method.** `TraceAttributeInterceptor.CompiledAttribute.applyTo` now protects typed conversion/`toString()` and searchable-key registration; failures log a WARN and remaining attributes apply. Red (recorded): `given_valueWhoseToStringThrows…` — `IllegalStateException("toString must not break tracing")` escaped the business call. Fixture: `TokenService.explodeOnToString()` + `IdpServiceFixture.ExplodingToString`.

**F5 — unambiguous nested values.** `OtlpJson` encodes every `KeyValueListValue` as `{"$kvlist":{...}}` (top-level maps stay plain; bytes stay `{"$bytes":…}`); `AttributeViews` decodes `$kvlist`/`$bytes` recursively (arrays, nested maps) and keeps untagged objects as kvlists for pre-tag rows. Red (recorded): `given_kvlistWithTagLikeKeys…` — a kvlist with sole key `$bytes` decoded as `bytes`. Green: that test (sole `$bytes`/`$kvlist` keys stay kvlist), existing `TraceAssemblerIT` kvlist/bytes/mixed-array round-trips, P-07's updated `'{"$kvlist": {"inner": "x"}}'` expectation. Doc: 04 §5.2 kvlist row + deviation note.

**F6 — limit overflow.** `QueryProperties` rejects `maxSpansPerTrace`/`maxPageSize == Integer.MAX_VALUE` (so `limit + 1` cannot overflow). Test: `QueryPropertiesIT.given_intMaxLimit…` (MAX_VALUE fails for both, MAX_VALUE−1 binds).

## Cleanup from the interrupted convention packet

- `JdbcProbe`: class/`tableOwner` Javadoc and the PgJDBC comment translated to Russian; `spanCount` wraps the nullable `queryForObject` in `Objects.requireNonNull(…, "count(*) returned no row")`.
- P-14: the `PREPARE` prefix and the `EXPLAIN ANALYZE EXECUTE` statement are text blocks now (only the dynamically numbered SQL tail is concatenated).
- New files/comments are Russian; text blocks, constructor injection and named parameters swept over all files touched here.

## Verification

- Focused red→green runs per finding as recorded above (F2 red not separately recorded — see note).
- `mvn spotless:apply` clean; `cd tcs-v2 && mvn verify` — **BUILD SUCCESS**, all 9 modules: tc-domain 146, tc-test-infra 12, tc-persistence 32 ITs + 2 ArchUnit, starter 38, migrator 7 ITs + 4, ingester 25 ITs + 2 golden, query-api 39; all JaCoCo gates met.
- No unresolved items. `docs/knowledge-base/index.html` untouched; no Phase 4 work; nothing committed.


## Orchestrator acceptance (2026-12-03)

- Re-ran `mvn spotless:apply && mvn verify` on the final tree: **BUILD SUCCESS** in 47.5 s, all 9 modules, 305 tests, zero failures/errors/skips; all coverage gates passed.
- Re-scanned forbidden JDBC/injection/Optional patterns and stale cursor/interval contracts. Raw `JdbcTemplate`/`JdbcOperations` occur only in the architecture rule that forbids them; no positional SQL, `@Autowired`, `@Value`, `matchedAt` or lossy `toMillis()/1000` conversion remains.
- Corrected the remaining partition-function excerpt in 04 to `HH24MISSUS` and narrowed pagination wording to the guarantee actually tested: late spans cannot move an already matching trace across the cursor.
- Independently verified the final knowledge base in Chromium: eight SVG flows, autoplay/full loop, offscreen/hidden pauses, reduced motion, anchors, desktop/mobile overflow and zero JavaScript errors.
