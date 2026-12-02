# Report 3a-qry — Phase 3 step a: query-api application API (3a-2)

**Status:** DONE

## What exists now

All in `tcs-v2/tc-query-api`, package `ru.aasmc.tracing.collector.query`, Russian self-contained Javadoc, `-Werror`/Spotless clean:

- Services (interfaces): `TraceAssembler.assemble(TraceId)`; `AttributeSearch` (`parseCriteria`, `search`, `attributeKeys`); `BusinessOperationService` (`definitions`, `operation(name, KeyValue)`, `operationsOf(TraceId)`).
- Search types: `SearchCriteria` (criteria, from/to, limit, `@Nullable Cursor`, `List<String> warnings`), `Cursor` (`parse`/`encode` stubs throw `UnsupportedOperationException`), `TraceSearchPage`.
- Views (03 §4.4 shapes): `TraceView`, `TraceSummaryView`, `SpanView`, `AttributeView`, `EventView`, `LinkView`, `ScopeView`, `ResourceView`, `BusinessOperationView` (+ nested `OperationTraceView`, `LinkingValue`), `BusinessOperationDefinitionView` (per-key `seenInWindow`).
- Errors: `QueryViolationException` + `QueryErrorCode` (NO_CRITERIA, TOO_MANY_CRITERIA, INVALID_TIME_RANGE, INVALID_CURSOR, TRACE_NOT_FOUND, UNKNOWN_DEFINITION); `QueryTimeoutException` (statement timeout, A-12).
- Config: `QueryProperties` (`tcs.query.*`, all limits of 03 §4.10 + `default-page-size`), `BusinessOperationProperties` (`tcs.business-operations.*`, `List<BusinessOperationDefinition>`; compact constructor validates unique names + `WalkLimits`); both fully implemented, defaults added to `application.yaml`; `@ConfigurationPropertiesScan` added to `QueryApiApplication`.

## Verification

- Command: `cd tcs-v2 && mvn verify -pl tc-query-api -am`
- Result: BUILD SUCCESS — tc-domain 145, tc-test-infra 12, tc-persistence 32, tc-query-api 1 (`QueryApiApplicationIT` boots the context with the new properties bound); no new tests (step a).

## Deviations from the brief / design (signature decisions the docs left open)

- View records live in the application layer with the exact 03 §4.4 wire shapes (hex-string ids, `AttributeView.type`/`value`, int as decimal string): SD-05/07/09 pass them from services to controllers unmapped and A-08 asserts their content, so Phase 5 serializes them directly instead of defining separate DTOs.
- Clamping warnings are `SearchCriteria.warnings` (`List<String>`, English, e.g. for `Warning` headers); `TraceSearchPage` stays `(traces, nextCursor)` as SD-07 shows.
- `parseCriteria` takes `List<KeyValue>` (REST adapter strips the `attr.` prefix) and raw strings for from/to/cursor so parse errors carry stable codes; limit outside [1, max-page-size] is clamped with a warning (design pins clamping only for `from`; no error code exists for limit).
- `BusinessOperationProperties` validates in compact constructors instead of `@Validated` — binding failure fails start-up exactly as A-11 asserts, without a new validation dependency.
- `QueryProperties.default-page-size` (20): 03 §4.7 pins the default but §4.10's table omits it.
- `EventView`/`LinkView` shapes were unpinned: `(name, time, attributes)` and `(traceId, spanId, traceState, attributes)`; per-event/link `dropped` counts omitted (`SpanView` has no dropped-count field either).
- `BusinessOperationView.start/end` are `@Nullable` (empty operation → 200 with no traces); `operationsOf` ordered by definition name for determinism.
- `KEY_NOT_IN_DEFINITION` stays the domain `DomainViolationException` from `OperationLinker`; Phase 5 maps both exception types.

## Follow-ups for the orchestrator

- Span-by-id (`SpanMatches`) is not in 3a-2 and SD-06 routes controller → `TraceReader` directly; Phase 5 needs a thin mapping (or a small step-a addition) for it.
- Suggested next packet: 3a tests step b/c for query-api (A-08…A-12) once implementations are scheduled; `AttributeSearch` impl will need the retention window (`tcs.retention.window`) for clamping — decide where that property lives for the query side.
