# Brief OS Phase 3 — read session, trace readers and attribute search (MVP)

## Goal

Implement Tasks 3.1–3.3 of `agent/design-v2/11-opensearch-migration-plan.md`: OpenSearch trace/span reads, exact summaries/links, attribute search and autocomplete with unchanged public REST semantics. One node/one primary shard/zero replicas. Small functional datasets only; no load/HA/sharding or PostgreSQL data migration.

## Baseline and constraints

- Phase 0 `adf77a5`, Phase 1 `5ff33d2`, Phase 2 `0734271`. Ordinary writer/retention is OpenSearch; important/settings/operations remain on their current adapters until their phases.
- Follow ADR-OS-05…07/12, approved Task 0.2 PIT/composite findings, existing `StorageContractIT`, `QueryTransactions`, `TraceReaderIT`, `TraceSummaryRepositoryIT`, `AttributeSearchRepositoryIT`, `AttributeKeyRepositoryIT` and `QuerySnapshotIT`.
- **Document all new production code** in Russian, including PIT lifecycle, strict response validation, cursor intersection and ordering. No FQDN.
- Do not introduce a backend switch or dual write. Replace only ordinary read ports in this phase. Keep important fallback/projection/settings adapters intact. Tests must not seed ordinary data solely into JDBC when readers are OpenSearch: migrate fixtures to the real OpenSearch writer/provisioner and delete ordinary buckets through real retention fixtures.

## Task 3.1 — query execution and read session

1. Implement `OpenSearchQueryExecutor`, `OpenSearchReadSession`, `OpenSearchQueryExceptionTranslator` and focused ITs. A business request gets one short-lived PIT over exactly the aliases it needs, with `allow_partial_pit_creation=false`, minimal keep_alive and guaranteed deletion in `finally`/AutoCloseable.
2. PIT IDs never enter public cursors/API. Realtime GET/settings/lease/CAS do not use PIT. Search_after always includes the documented tie-breaker and uses returned PIT/after values correctly.
3. Strictly reject HTTP/client failures, `timed_out`, `terminated_early`, failed/skipped/incomplete shards and partial PIT/search results. Preserve the approved client-3.11 PIT caveat: do not serialize forbidden `ignore_unavailable` into PIT searches; keep `allow_partial_search_results=false` and exact total tracking.
4. Map server/client deadline behavior to the existing `QueryTimeoutException`/ProblemDetail without turning partial data into success. Test success, error, timeout, PIT cleanup, index deletion during paging and the golden `opensearch-partial-shard-failure` case.
5. Integrate only converted query services/repositories with the new session. Remaining JDBC services may retain `QueryTransactions` until their phases; do not force a global transaction change that breaks them.

## Task 3.2 — trace/span readers, summaries and links

1. Implement `OpenSearchTraceReader`, `OpenSearchTraceSummaryRepository`, `OpenSearchTraceAttributeLinks` and focused ITs against the real OpenSearch writer. Replace ordinary readers/summaries/links in query configuration while preserving important routing.
2. Trace by ID: exact `trace_id` + existing `receivedFrom` bound, routing, `(start_time,span_id)` order and search_after up to the existing 10,000 limit. Load resources only from buckets containing returned spans; Phase 2 fan-out guarantees their presence. Preserve absent-resource behavior and full JSON assembly.
3. Span by ID: exact keyword query and existing `(start_time DESC,trace_id DESC)` order/limit. Trace summary for page IDs (≤100): exact span/error counts, start/end, service set and root selection (no parent first, then start/unsigned span ID). Verify aggregation residual counts; no cardinality or unexamined truncated terms.
4. Attribute links implement exact pairs and trace IDs needed by `OperationLinker` with source filtering and no N+1 per trace. Preserve late bridge and split-trace behavior.
5. Run shared `TraceReaderIT`, `TraceSummaryRepositoryIT`, `TraceAttributeLinksIT`, trace assembler and golden trace tests against OpenSearch without changing their expected results.

## Task 3.3 — attribute search and autocomplete

1. Implement `TraceIdCursorStream`, `IntersectingTraceIdStream`, `OpenSearchAttributeSearchRepository`, `OpenSearchAttributeKeyRepository` and focused ITs using composite `trace_id DESC` streams and returned `after_key` in one PIT.
2. Deduplicate exact `(key,value)` criteria. Perform bounded k-way merge: advance lower descending IDs, emit only heads present in every stream, stop at `limit+1`. Memory is `criteriaCount × aggregationPageSize`, never all matching IDs. Bound concurrent criterion streams with existing query permits.
3. Preserve `[from,to)`, `receivedFrom`, cursor trace ID and late-span/live-keyset behavior. Initialize every stream after the public cursor for the next page. Cover disjoint streams, exhaustion, exact page size, eight criteria, duplicates, late spans and 100 small pages without duplicates/gaps.
4. Autocomplete uses exact composite key/value streams, optional prefix only for values, deterministic ordering and `limit+1` overflow detection. No unverified `terms(size=N)` or approximate counters.
5. Run shared attribute repository/controller tests and the full golden `StorageContractIT` with ordinary OpenSearch data and the current important adapters. Preserve exact JSON, cursors, dataAsOf, empty pages and errors.

## Verification and report

- TDD: focused red for correct reason, implementation, green. Small deterministic datasets; no load tests.
- Run Spotless, `mvn verify -pl tc-query-api,tc-opensearch -am` and `git diff --check`. Include existing JDBC important/settings/operation tests and Phase 0 spikes.
- Do not edit plan/STATE/README/KB and do not commit. Write `agent/orchestration/reports/os-phase3.md` with DONE/BLOCKED, files, red/green, exact test totals, PIT/cursor/golden proof and deviations, under ~100 lines.

Return DONE/BLOCKED, changed files, verification and blockers.
