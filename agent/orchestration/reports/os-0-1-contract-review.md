# Independent re-review — OS-0.1 PostgreSQL golden contract

**Verdict: APPROVE**  
**Risk: LOW**

All findings from the previous review are resolved. No new blocking correctness, isolation, JDBC, or contract-coverage issues were found in the actual diff.

## Resolution of previous findings

### Analytics filtering — resolved

**Location:** `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/StorageContractIT.java:227`, `:839-850`, `:431-434`.

`assertAnalyticsContract` filters only the `results` array by the four fixture UUIDs, preserves their API order, and compares the resulting array exactly. The deep-copied response retains exact assertions for `window`, `from`, `to`, `dataAsOf`, and `warnings`; foreign top-level data is not discarded. Duplicate/missing/reordered fixture results still fail the comparison.

The isolation probe first proves that the foreign enabled widget is present in the real response and then applies the golden assertion, so the filter is demonstrably exercised rather than vacuous.

### Global projector interaction — resolved with an explicit contract boundary

**Location:** `StorageContractIT.java:124-150`, `:529-590`; `agent/orchestration/reports/os-0-1-contract.md:18`.

There is no remaining call to `OperationProjector.runOnce`, global requeue, global queue cleanup, or global important-flag/cleanup pass. The fixture uses the real `OperationLinker`, `TraceAttributeLinks`, and `OperationProjectionRepository` inside a `REPEATABLE_READ` transaction. Its owned list covers every fixture trace that can participate in `contract.login`; each item is projected once, the local deque is bounded by its input size, and merge/correlation results are asserted explicitly. The local checkpoint is fixture-owned and removed during cleanup.

This helper is **fixture seeding, not a replacement for the production projector contract**. It does not prove scheduler behavior, pending-queue ordering/CAS, the production `all-definitions` lock, requeue, or global cleanup. Those behaviors remain covered by the existing real `OperationProjectorIT`, which was included in this review's focused run. For OpenSearch, the full projector/lease/queue contract remains mandatory under migration-plan Tasks 6.1 and 6.2 and the final queue-drain acceptance; the golden helper must not be cited as evidence for those requirements.

### Isolation probe and cleanup — resolved

**Location:** `StorageContractIT.java:424-453`, `:490-527`, `:934-954`.

The probe installs the most adversarial relevant state: a foreign enabled widget, a lowest-UUID pending request with `request_version=7` and NULL processed version, and an ancient foreign operation. After golden processing it verifies the exact pending versions, enabled widget, and continued existence of the foreign operation. Thus a return to global queue consumption or ancient-operation cleanup would fail the test.

Cleanup is restricted to fixture/probe definition names, trace IDs, widget IDs, work requests, and settings prefixes. It is idempotent and is followed in the probe by explicit checks that all fixture/probe widgets, work, and projections are removed. Foreign state is asserted unchanged **before** the test deliberately removes its own probe rows.

### Exact replay counts — resolved

**Location:** `StorageContractIT.java:592-607`, `:776-789`; `tcs-v2/tc-query-api/src/test/resources/storage-contract/expected/rest.json:2-7`; `agent/orchestration/reports/os-0-1-contract.md:30`.

After the committed-prefix write and two complete replays, the test asserts the entire initial batch: **4 spans, 25 indexed attribute rows, and 3 resources**. The attribute count covers all four initial trace IDs, and the resource count covers gateway, auth, and worker hashes. The report's duplicate-free claim now matches the executable assertions.

## Remaining verified contract boundaries

- All **21/21 OpenAPI operations** remain covered with exact static JSON expectations, including nulls, array order, cursors, errors, and empty bodies.
- `StorageContractIT.java:477-488` remains only a deferred OpenSearch shard-case declaration. It is not executable PostgreSQL shard evidence; a real shard-failure test is still required in Task 0.2/3.1.
- Replay after partial write remains an honestly disclosed committed-prefix model, not a claim of an intra-call PostgreSQL transaction failure.
- No production or OpenAPI files are present in the reviewed diff. Existing repository EXPLAIN and transaction assertions remain unchanged.

## Independent verification

Executed without source edits:

```text
mvn verify -pl tc-persistence,tc-query-api -am \
  -Dit.test=StorageContractIT,OperationProjectorIT,AttributeSearchRepositoryIT,JdbcOperationProjectionRepositoryIT \
  -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false
```

Result: **BUILD SUCCESS**. Targeted integration tests: `StorageContractIT` **5/5**, `OperationProjectorIT` **8/8**, `AttributeSearchRepositoryIT` **6/6**, `JdbcOperationProjectionRepositoryIT` **5/5** — **24/24**, zero failures/errors/skips. Both JSON resources parse and `git diff --check` passes. The full 372-test reactor run reported by the implementer was not repeated during this re-review.
