# Brief 3a-qry — Phase 3 step a: query-api application API (plan item 3a-2)

## Goal

The module `tcs-v2/tc-query-api` gains its application-layer API: the types of plan item 3a-2 with full Russian Javadoc contracts, compiling under `-Werror`. Stub bodies throw `UnsupportedOperationException` (plan §0.1 step-a convention). No REST controllers — those are Phase 5.

## Scope

- Module: `tcs-v2/tc-query-api`, package `ru.aasmc.tracing.collector.query` (sub-packages as the design dictates).
- Types: `TraceAssembler`, `AttributeSearch` (+ `SearchCriteria`, `Cursor`), `BusinessOperationService`, `BusinessOperationProperties` (`@ConfigurationProperties` with definition validation), `QueryProperties`.
- Out of scope: REST/DTO/security (Phase 5), implementations beyond stubs, tests (step c).

## Contracts

Read before writing:

- `agent/design-v2/03-low-level-design.md` §4 — the query sections: `TraceView` shape (resources, typed attributes, events, links), truncation rules, criteria parsing and clamping with warnings, cursor round trip, limits, error codes (`NO_CRITERIA`, `TOO_MANY_CRITERIA`, unknown definition / foreign key, `QUERY_TIMEOUT`), business-operation definitions and `seenInWindow`.
- `agent/design-v2/06-use-cases.md` — the query use cases (UC-05 and the search/operation ones).
- `agent/design-v2/05-domain-model.md` §3–§4 — `TraceSummary`, `BusinessOperationDefinition`, `OperationLinker`, `CorrelationLookup`, `WalkLimits`.
- The persistence read ports in `tcs-v2/tc-persistence/src/main/java/ru/aasmc/tracing/collector/persistence/`: `TraceReader`, `AttributeSearchRepository` (two overloads — no `Optional` parameters), `TraceSummaryRepository`, `AttributeKeyRepository`, `TraceAttributeLinks`.

Key semantics the Javadoc must pin down: clamping returns a warning (how is it represented — a result wrapper? check 03 §4), cursor opacity (the API layer must not expose SQL keyset details), definition validation at startup (duplicate names/keys, empty keys → context fails), timeout mapping to `QueryTimeoutException`.

## Rules

- `agent/orchestration/CONVENTIONS.md` and `CLAUDE.md` are binding: Russian Javadoc, self-contained, no `Optional` parameters, `-Werror`, Spotless.
- Verify with: `cd tcs-v2 && mvn verify -pl tc-query-api -am` (BUILD SUCCESS, no new tests).

## Report

Write `agent/orchestration/reports/3a-qry.md` per the template, return it verbatim. Flag every signature decision the docs did not pin down. Cap: ~40 lines.
