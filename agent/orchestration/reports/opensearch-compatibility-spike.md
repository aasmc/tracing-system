# OS-0.2 OpenSearch compatibility spike

**Verdict: DONE for server 3.10.1 + client 3.11.0 + starter 3.1.5 — all executable checks pass; starter-only design rejected. Production remains PostgreSQL.**

## Deliverables and environment

- Created standalone `tcs-v2/tc-opensearch/pom.xml` and three IT classes under `ru.aasmc.tracing.collector.opensearch.spike`: compatibility, composite cursor and Boot starter spikes.
- The module is absent from the root reactor. No production, Compose, plan, STATE, Task 0.1, or KB file was changed; no commit was created.
- Runtime: OpenJDK `25+36-3489`, Maven 3.9.9, macOS/aarch64, Docker 29.1.3. Compilation uses inherited `release=25`, `-Xlint` and `-Werror`.
- Server/image: OpenSearch `3.10.1`, `opensearchproject/opensearch:3.10.1`, arm64 digest `sha256:02358b2be62b268a404a54581184d027ac0dfa8f875be15fe4c4fa3f8884f464`.
- Current client: `org.opensearch.client:opensearch-java:3.11.0`, official `ApacheHttpClient5Transport` and `org.opensearch.client.json.jackson3.JacksonJsonpMapper`; no server/client substitution, mocks, or JSON exclusions.
- Test containers alone have security disabled, 512 MiB heap per node, label `ru.aasmc.tracing.opensearch-spike=os-0-2`.

## Official compatibility gate and dependencies

The current official [COMPATIBILITY.md](https://github.com/opensearch-project/opensearch-java/blob/main/COMPATIBILITY.md) declares client 3.x compatible with OpenSearch 1.x–3.x, but lists only JDK **8 / 11 / 17 / 21**. **JDK 25 is not officially listed.** The green runtime evidence below must not be represented as upstream JDK 25 support.

`mvn -f tc-opensearch/pom.xml dependency:tree -Dscope=test` succeeded and showed coexistence without exclusions:

```text
org.opensearch.client:opensearch-java:3.11.0
+- org.apache.httpcomponents.client5:httpclient5:5.6.5
+- org.eclipse.parsson:parsson:1.1.9
+- com.fasterxml.jackson.core:jackson-core:2.21.8 (JDK baseline runtime)
\- com.fasterxml.jackson.core:jackson-databind:2.21.8 (JDK baseline runtime)
tools.jackson.core:jackson-core:3.3.0
tools.jackson.core:jackson-databind:3.3.0
\- com.fasterxml.jackson.core:jackson-annotations:2.21
org.opensearch.client:spring-data-opensearch-starter:3.1.5
+- org.opensearch.client:opensearch-rest-client:3.10.0
\- co.elastic.clients:elasticsearch-rest5-client:9.4.9 (through Boot Elasticsearch)
org.junit.jupiter:junit-jupiter:6.1.3 (API/params/engine/platform also 6.1.3)
```

All direct document types and the transport mapper now use Jackson 3 (`tools.jackson`); Jackson 2 document imports were removed. Jackson 2 core/databind remains the client's JDK-baseline runtime dependency and is not used for current documents. Maven Central metadata confirmed latest stable client 3.11.0, Testcontainers 2.0.5 and AssertJ 3.27.7; test-only JUnit was updated to 6.1.3 and Jackson to 3.3.0. A local JUnit BOM and explicit Jackson core keep all aligned without changing Boot 4.1.3 or production dependency management.

The [3.11.0 release](https://github.com/opensearch-project/opensearch-java/releases/tag/v3.11.0) is a multi-release JAR with a JDK 8 baseline and Jackson 3 support. Its manifest has `Multi-Release: true`. On Java 25 the test proved that `JacksonJsonpMapper.class` is loaded from `META-INF/versions/21/org/opensearch/client/json/jackson3/` (classfile major 65), not merely present in the archive. No JSON exclusion or artifact substitution was used.

A real first run exposed the new supplied-mapper rule: Jackson 3 enables `FAIL_ON_TRAILING_TOKENS` by default, while `_source` is read from the middle of an enclosing response. The official [3.11.0 mapper Javadoc](https://github.com/opensearch-project/opensearch-java/blob/v3.11.0/java-client/src/main/java21/org/opensearch/client/json/jackson3/JacksonJsonpMapper.java) requires disabling that feature for a supplied mapper. Final direct configuration uses `JsonMapper.builder().disable(FAIL_ON_TRAILING_TOKENS).build()` and asserts it; deprecated `textValue()` calls were migrated to `stringValue()`.

## Historical 3.10.0 evidence — not current-version proof

- The earlier server 3.10.1 + client 3.10.0 spike passed the same real checks with explicit Apache transport and Jackson 2 documents. Its final Boot-starter 3.1.4 / RestClient 3.8.0 characterization was 11/11 green in two runs (36.399 s and 36.022 s), with the same deprecated `RestClientTransport` finding. Those starter versions are historical, not the current result.
- This historical PASS is retained only for comparison. Every result and command total below belongs to the new 3.11.0/Jackson 3 execution.

## Additional Spring Boot starter spike

- Added latest Boot-4.1-compatible `spring-data-opensearch-starter:3.1.5` only in test scope with direct `opensearch-java:3.11.0`. The official [3.1.5 release](https://github.com/opensearch-project/spring-data-opensearch/releases/tag/v3.1.5) updates the client line, and its POM targets Boot 4.1.3 and `opensearch-rest-client:3.10.0`. The documented native-client switch required excluding `opensearch-rest-high-level-client`; that deprecated class is absent. No transport or client beans were replaced manually.
- **Real Boot 4.1.3 context and real CRUD: PASS.** The auto-configured native `OpenSearchClient` executed index create, document create/real-time GET, CAS update/GET and CAS delete/GET against the shared real 3.10.1 server.
- **Apache transport gate: FAIL for starter-only auto-configuration.** The single actual `OpenSearchTransport` bean is `org.opensearch.client.transport.rest_client.RestClientTransport`, bytecode-marked `@Deprecated`; it is not `ApacheHttpClient5Transport`. A successful CRUD call does not hide this result. The starter retains `opensearch-rest-client:3.10.0`.
- `elasticsearch-rest5-client:9.4.9` activated a parallel `ElasticsearchRestClientAutoConfiguration` on the first run. Final context explicitly excludes that class plus `ElasticsearchClientAutoConfiguration` and `DataElasticsearchAutoConfiguration`; all three are absent. These exclusions address only Elasticsearch auto-config, not OpenSearch's deprecated transport.
- **Actual mappers: PASS with caveats.** Boot application JSON is `tools.jackson.databind.json.JsonMapper` (Jackson 3); there is no Jackson 2 `ObjectMapper` bean. The auto-configured JsonpMapper is `org.opensearch.client.json.jackson3.JacksonJsonpMapper`, with a separate Jackson 3 mapper instance. Dependency tree still confines Jackson 2 core/databind to `opensearch-java`; no JSON exclusions were added.
- **Recommendation: NO-GO for starter-only auto-config under the Apache transport requirement; GO with the already-tested explicit configuration.** Starter saves property binding but still needs native-client exclusions, three Elasticsearch exclusions and a complete transport replacement to satisfy ADR-OS-01. Explicit configuration is smaller conceptually and controls transport/mapper directly. Spring Data repositories are not proposed for adapters.
- Task 1.1 must explicitly configure Apache `HttpClientConfigCallback` with TLS trust/key material, hostname verification and credentials plus a TLS-aware pooling connection manager. `ConnectionConfig` needs connect/socket timeouts; `RequestConfig` needs connection-request/response timeouts. Pool max total/per-route, connection TTL/keep-alive and idle eviction require conscious production values and benchmark validation. Apache defaults (1 s connect, 30 s response, 10 per-route/30 total connections) and the starter's RestClient-only `opensearch.*` settings must not be inherited accidentally. Transport close belongs to bean lifecycle.

## Real-server results

- **CRUD/idempotency/CAS/routing: PASS.** create/get/bulk/update/delete executed. Repeated deterministic create returned real HTTP 409; real-time GET with the original routing returned the original `content_hash` after both identical and conflicting duplicate attempts. Stale update and delete with `if_seq_no/if_primary_term` returned 409; current CAS succeeded. `_search_shards` selected two genuinely different routes on a two-primary-shard index; wrong-route GET/search found nothing, correct-route calls found the document.
- **Independent Bulk errors: PASS.** A two-item request returned normally (Bulk HTTP 200) with `errors=true`: valid create was 201, invalid strict-root document was 400 `strict_dynamic_mapping_exception`. Every item and successful shard result was inspected; the valid document persisted and the invalid one did not.
- **Initial bulk-size bound: PASS.** Real `application/x-ndjson` contained 1,000 index operations and **12,442,000 bytes**, inside 5–15 MB. Response was HTTP 200, `errors=false`; all 1,000 items were inspected as 201/created with one successful shard and no item error. Exact tracked total was 1,000.
- **Two-data-node durability: PASS.** Real two-node cluster reported 2 nodes/2 data nodes, green health, 1 active primary + 1 active replica, 2 active shards and 0 unassigned. Effective `index.translog.durability=request` was read back. Bulk used `wait_for_active_shards=2`; every item reported `_shards.total=2`, `successful=2`, `failed=0`. No one-node timeout was counted as success.
- **Composite cursor: PASS.** Unique `trace_id DESC` streams crossed signed-long boundaries. Eight buckets arrived as pages 3/3/2 then empty; six buckets arrived 3/3 then empty (exact boundary). Continuation always used returned `after_key`; no duplicates/gaps occurred. Exact source totals were 16 and 6 documents, including duplicate documents collapsed into unique trace buckets. Deduplicated criteria fed a same-PIT k-way merge and returned the exact four-ID intersection. Page memory stayed at the configured three buckets per criterion.
- **No pipeline shortcut:** `bucket_selector` is not used. Official [CompositeAggregationBuilder](https://github.com/opensearch-project/OpenSearch/blob/main/server/src/main/java/org/opensearch/search/aggregations/bucket/composite/CompositeAggregationBuilder.java) returns `BucketCardinality.NONE` because composite buckets cannot be consumed as required by pipeline aggregations. Official [composite documentation](https://docs.opensearch.org/latest/aggregations/bucket/composite/) requires `after_key`, not a copied last bucket.
- **Multi-alias PIT: PASS.** PIT targeted two aliases with `allow_partial_pit_creation=false`; shard counts were 2/2 successful, 0 failed. Three `search_after` pages returned six exact unique traces with strict timeout, `timed_out`, `terminated_early`, total-relation and shard checks. `finally` deletion returned success and `getAllPits` proved absence.
- **Golden deferred `opensearch-partial-shard-failure`: EXECUTED/PASS.** After a valid first PIT page, one backing index was deleted. The next page was rejected rather than accepted as partial data; creating a new PIT over the now-missing alias also failed. PIT cleanup still succeeded. No successful partial response was exposed.
- **Mapping/source fidelity: PASS.** `date_nanos` preserved and sorted four adjacent nanosecond values. Lowercase fixed-width keyword IDs sorted lexicographically across `7fff…/8000…` and unsigned-long boundaries. Root `dynamic:strict` rejected an unknown root field; arbitrary `attributes/events/links/scope_attributes` used `dynamic:false`, created no nested mappings and were not searchable.
- Raw `_source` returned by `_source` GET was byte-for-byte equal to the submitted valid JSON, including whitespace and repeated array entries. The Jackson 3 semantic tree matched the raw JSON. int64 min/max, `Double.MAX_VALUE`, `Double.MIN_VALUE`, negative zero, finite doubles, current-domain string forms `NaN`/`Infinity`/`-Infinity`, tagged kvlist (including literal `$bytes`) and base64 bytes round-tripped without type weakening.

## PIT/transport findings and warnings

- OpenSearch rejects an explicitly serialized `ignore_unavailable=false` on a PIT search with `action_request_validation_exception: [indicesOptions] cannot be used with point in time`. Final requests omit that option and rely on its documented default `false`; `allow_partial_search_results=false` remains explicit. Production code must not blindly serialize every ordinary-search indices option onto PIT.
- With this Apache transport, document-level create/CAS HTTP 409 is surfaced as `ResponseException` whose `status()` is 409, not necessarily `OpenSearchException`. Callers must handle the official transport's checked HTTP exception accurately.
- Expected test-only build warnings: empty main jar/JaCoCo missing main classes, Maven Jansi native-access and Guava `Unsafe` warnings on JDK 25. None hid a test failure or changed dependencies.
- Early red runs fixed spike-only node naming, a one-shard routing assumption, invalid duplicate-object-key fixture input and assertion/model mistakes. The starter run also exposed the Elasticsearch auto-config above. Final checks below are consecutive green characterization runs; the negative starter transport result is deliberate and remains visible.

## Commands, totals, cleanup and recommendation

- `mvn -f tc-opensearch/pom.xml test-compile -DskipTests`: **BUILD SUCCESS**, three test sources, Java 25 `-Werror`.
- `mvn -f tc-opensearch/pom.xml spotless:check`: **BUILD SUCCESS**, three files clean.
- `mvn -f tc-opensearch/pom.xml verify` (twice with current pins): **BUILD SUCCESS** both times, 37.827 s and 36.731 s. Each run: **11 tests, 0 failures, 0 errors, 0 skipped** (`OpenSearchCompatibilityIT` 9, `CompositeCursorIT` 1, `OpenSearchStarterIT` 1), all with server 3.10.1, client 3.11.0, starter 3.1.5, JUnit 6.1.3 and Jackson 3.3.0.
- Each full run created three OpenSearch containers (one shared single node plus a bounded two-node cluster) and one Ryuk container. Final `docker ps` showed no running containers; the spike network was removed. Existing Compose networks were left untouched.
- `git diff --check`: **PASS**.

**Recommendation: GO to Task 0.3 benchmarking with client 3.11.0, Jackson 3 mapper and explicit `ApacheHttpClient5Transport` configuration**, carrying the unofficial-JDK-25 risk and the PIT/transport findings above. Starter-only auto-configuration is a NO-GO for the mandatory transport, and repositories remain outside the adapter design. This is not approval for production capacity or official JDK 25 support.
