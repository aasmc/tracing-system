# Independent final re-review — OpenSearch Phase 4 MVP

**Verdict: APPROVE**  
**Risk: LOW**

All previously reported findings are resolved. The corrected important-loader regression test now performs a real, refreshed write between the span and attribute reads and proves that the write occurred exactly once. No new correctness, concurrency, lifecycle or test-quality problems were found in the reviewed change.

## Findings

No open critical, major or minor findings.

## Resolution of the last finding

**Location:** `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/important/OrdinaryImportantBatchLoaderIT.java:57-81`.

- The client now overrides `search`, not `createPit`.
- The first search completes against the initial span snapshot. On the second search—the attribute-family read—`fixture.write(batch(LATE, ...))` executes before `super.search`; the fixture uses its separate client and refreshes the ordinary read aliases.
- `assertThat(mutations).hasValue(1)` proves that the mutation actually ran exactly once, eliminating the previous self-confirming fixture.
- Assertions still require only `FIRST` spans/attributes/resources. Under the fixed multi-alias PIT, `LATE` is invisible; under the former separate-PIT implementation, the new attribute PIT would observe the refreshed `LATE` attributes and the test would fail.

## Previously resolved production findings

- **Important loader shared snapshot:** `OrdinaryImportantBatchLoader.java:53-83` opens one try-with-resources session over `span-read-v1`, `attribute-read-v1` and `resource-read-v1` and passes it to every family read. Family `_index` filters and explicit `unmappedType(Keyword)` support deterministic multi-alias searches.
- **Operation analytics shared snapshot:** `AnalyticsService.java:61-75` owns the PIT; `DelegatingAnalyticsRepository.java:75-101`, `:111-156` passes it through criteria, membership and group values; `OpenSearchOperationCriteria.java:39-58` uses that session instead of per-page PITs.
- `OpenSearchSnapshotIT` covers writes before analytics/operation group values and linking values, exclusion of late data and empty `getAllPits()` after responses. The JDBC operation projection remains an allowed Phase 6 dependency, not dual write.

## Confirmed strengths

- Registry merge computes min `firstReceivedAt`, max `lastReceivedAt` and OR errors; expiry changes only for new rule IDs, preserving old rule snapshots.
- Children and registry writes are deterministic and CAS-based. DELETING rejects writes and resource `last_seen_at` merges use realtime seq/term CAS.
- Reader/search applies live registry filtering to children, stats, links and important-operation lookup.
- Cleanup is children-first and registry-last with fencing checks before destructive steps and final LIVE/fencing verification. Partial retries are covered.
- Production `tc-opensearch` contains no Spring JDBC/`JdbcAnalyticsRepository`; `OpenSearchDependencyArchitectureTest` passes 2/2. No production dual write or new inline FQDN violation was found in the reviewed delta.

## Verification performed

Ran without load:

```text
mvn verify -pl tc-ingester,tc-query-api,tc-opensearch -am \
  -Dit.test=OrdinaryImportantBatchLoaderIT,OpenSearchImportantCleanupIT,OpenSearchSnapshotIT,StorageContractIT \
  -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false
```

Result: **BUILD SUCCESS**. Current Failsafe XML reports confirm **15/15 selected integration tests**, zero failures/errors/skips:

- `OrdinaryImportantBatchLoaderIT`: 1/1, including the real inter-family mutation.
- `OpenSearchImportantCleanupIT`: 6/6.
- `OpenSearchSnapshotIT`: 3/3.
- `StorageContractIT`: 5/5.

The same reactor run also confirms `OpenSearchDependencyArchitectureTest` 2/2. `git diff --check a4fa19c --` is clean. The implementer-reported full 585-test green run was not independently rerun or used as a substitute for the focused verification above. No source code, plan or STATE was modified, no load test was run, and no commit was created; only this review report was updated.
