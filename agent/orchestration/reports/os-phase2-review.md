# Independent re-review — OpenSearch Phase 2 MVP

**Verdict: APPROVE**  
**Risk: LOW**

All previous findings, including the mixed fresh/stale conflict, are resolved. No new public-port, JDBC-writer, dependency, FQDN, or replay-correctness issues were found.

## Mixed fresh/stale — resolved

**Location:** `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/write/OpenSearchSpanBatchWriter.java:51-57`, `:67-97`, `:155-187`; `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/IngestService.java:178-218`; `IngesterConfiguration.java:93-100`.

The production writer now receives `resourceCache::isStale` as a `BiPredicate<Long, Instant>`. Every `(bucket, resourceHash)` pair is checked before creating its `ResourceRow`, content hash and Bulk operation. Fresh pairs are skipped even when another pair in the batch is stale, so their existing `seen_at` and content hash remain unchanged and cannot trigger a false 409.

`recordWrittenResources` independently applies the same freshness predicate and records only actually written stale pairs after the complete successful ingest. Fresh metadata is not advanced accidentally. The main constructor used by earlier writer tests retains write-all behavior, while production wiring uses the bucket-aware predicate.

`OpenSearchResourceFanOutIT` now covers two resource hashes across existing and new buckets. It verifies unchanged fresh `seen_at`/content hash, bucket-local values for new documents, freshness of all written pairs, and successful replay without conflict. This directly reproduces and closes the previously reported sequence.

## Compatibility and prior findings

- `SpanBatchWriter`'s public interface is unchanged; the new constructor is additive. `JdbcSpanBatchWriter` and its resource upsert behavior were not modified.
- Exact split/replay still creates one resource per required bucket/hash, with no extra documents or duplicates.
- Cache entries remain monotonic, bucket-scoped, commit-bound and retention-evicted. New-bucket freshness does not suppress writes.
- Previously identified inline FQDN references were removed. Updated Russian Javadoc explains the predicate, fan-out and actual-write cache semantics.
- No production dual write, backend switch, Spring Data repository, or new dependency problem was introduced.

## Independent verification

Ran without load:

```text
mvn verify -pl tc-ingester,tc-opensearch -am \
  -Dit.test=OpenSearchSpanBatchWriterIT,OpenSearchResourceFanOutIT,ResourceWriteCacheIT \
  -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false
```

Result: **BUILD SUCCESS** — `OpenSearchSpanBatchWriterIT` 9/9, `OpenSearchResourceFanOutIT` 2/2 and `ResourceWriteCacheIT` 5/5, **16/16 tests** with zero failures/errors/skips. `git diff --check 5ff33d2 --` is clean. No code, plan or STATE was modified and no commit was created.
