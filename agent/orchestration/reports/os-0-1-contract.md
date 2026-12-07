# OS-0.1 PostgreSQL golden storage/API contract

**Verdict: DONE**

## Deliverables

- Added `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/StorageContractIT.java`.
- Added versioned `tcs-v2/tc-query-api/src/test/resources/storage-contract/golden-dataset.json` (`schemaVersion=1`, `datasetId=postgresql-golden-2040-01-01`).
- Added hand-written exact responses in `tcs-v2/tc-query-api/src/test/resources/storage-contract/expected/rest.json`; no expected file is generated from an HTTP response.
- Strengthened `AttributeSearchRepositoryIT` with unsigned UUID/keyset ordering at equal microsecond starts and real storage termination through `pg_terminate_backend`.
- Strengthened `JdbcOperationProjectionRepositoryIT` with merged interval and both member-to-winner lookups; existing EXPLAIN/transaction tests are unchanged.
- No production, OpenSearch, Compose, plan, STATE, knowledge-base, or public DTO/OpenAPI changes.

## Fixture and executable contract

The fixture drives all writes and covers split/late spans, committed-prefix replay plus duplicate replay, scalar/array searchable forms, AND across spans and duplicate criteria, unsigned trace/span ordering, merge to the smallest UUID, important expiry via `MutableClock`, multi-value groups, 21-group overflow, and partial operations after ordinary expiry.
Exact JSON comparisons include meaningful nulls, arrays and their order, timestamps, `dataAsOf`, cursor values and next-page use, problem details, and 204 empty bodies. Only inherently generated UUIDs, deterministic resource hashes, and operation cursors use explicit expected-template substitutions.
Review isolation fixes: analytics retains exact top-level fields but selects results strictly by fixture widget IDs in API order. Projection uses the real linker/repository in a repeatable-read transaction over only fixture-owned trace IDs, with a local bounded drain to empty; it never calls the global projector, requeue, queue cleanup, or important-flag cleanup. The isolation probe inserts a foreign enabled widget, a lowest-UUID pending request, and an ancient foreign operation, then proves they remain unchanged. Cleanup removes and verifies all fixture/probe widgets, work, and projections only.

Endpoint checklist (21/21 OpenAPI operations):
- Ordinary `GET /traces` typed/first/next/empty, `GET /traces/{traceId}`, `GET /traces/{traceId}/business-operations`, `GET /spans/{spanId}`.
- Important `GET /important-traces` first/next/empty/expired, `GET /important-traces/stats` populated/zero, `GET /important-operations` first/next/errors/empty/expired.
- `GET /attribute-keys`, `GET /business-operation-definitions`, `GET /business-operations/{definition}` populated/empty/absent.
- Analytics `GET /analytics`, `/analytics/options`, `/analytics/attribute-values` with exact groups and overflow.
- Widgets and important rules: list/create/update/delete, exact timestamps/criteria, stale update/delete 409 and missing resource 404.

Negative boundary:
- Executable PostgreSQL timeout: real table locks produce exact 503 `QUERY_TIMEOUT`, never a partial page.
- Executable unavailable storage: a dedicated real PostgreSQL backend is terminated; repository raises `DataAccessResourceFailureException`, not an empty result.
- Executable replay after partial write: the real writer first commits the resources/spans prefix without indexed attributes, then the complete batch is replayed twice. Exact whole-initial-batch counts are 4 spans, 25 indexed attribute rows, and 3 unique resources, proving duplicate-free replay. A single PostgreSQL writer call is transactional, so an intra-call committed partial state is not claimed.
- Deferred OpenSearch-only case `opensearch-partial-shard-failure` is versioned in both fixture and expected model: no successful partial response and no visible partial results. PostgreSQL has no shard response to execute faithfully; Task 0.2/3.1 must replace this declaration with a real OpenSearch shard test.

## Red/green and acceptance evidence

- Initial focused contract run: 4 tests, 3 failures while characterizing ordinary-summary metadata and ProblemDetail JSON; subsequent runs exposed and fixed hand-written group-order/trace JSON expectations. Production behavior was not changed and no baseline defect was found.
- Final focused `StorageContractIT`: 5/5 green, including the deliberately contaminated foreign-state isolation probe. Focused persistence classes: `AttributeSearchRepositoryIT` 6/6 and `JdbcOperationProjectionRepositoryIT` 5/5 green.
- `mvn spotless:apply -pl tc-persistence,tc-query-api -am`: success.
- Required `mvn verify -pl tc-persistence,tc-query-api -am`: **BUILD SUCCESS**, 52.794 s; compiler, Spotless and all JaCoCo checks passed.
- Maven log totals: domain 173; test-infra 12; persistence 2 unit + 60 integration; query-api 125 integration. Total **372 tests**, 0 failures, 0 errors, 0 skipped.
- Both JSON resources parse successfully; `git diff --check` passes. Pre-existing README/STATE/plan/brief changes were left untouched. No commit created.

Deviations: only the explicit PostgreSQL committed-prefix model and deferred real-shard case described above; no requirement was silently dropped.
