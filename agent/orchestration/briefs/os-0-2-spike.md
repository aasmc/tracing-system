# Brief OS-0.2 — OpenSearch compatibility spikes

## Goal

Implement Task 0.2 of `agent/design-v2/11-opensearch-migration-plan.md`. Prove or reject the mandatory Java 25/Jackson/OpenSearch compatibility gate using real servers before any production OpenSearch adapter. OpenSearch server `3.10.1` and the latest `org.opensearch.client:opensearch-java:3.11.0` are the spike versions. Do not silently substitute Elasticsearch, another server/client version, a different transport, or a mocked cluster. Always select the latest stable dependency version available at implementation time, then pin its exact number after verification.

## Required reading and constraints

- Plan ADR-OS-01…07 and Task 0.2; official sources D1–D5, D10–D18, D21–D23 linked there.
- `agent/orchestration/CONVENTIONS.md`, `CLAUDE.md`, TDD/DoD in plan 09 §0.1/0.3/0.4.
- Java is 25 and Boot 4.1.3 application JSON is Jackson 3 (`tools.jackson`). Client 3.11.0 is a multi-release JAR supporting Jackson 3 on JDK 17+ while retaining a JDK 8 baseline. Use the Jackson 3 mapper on Java 25; do not keep Jackson 2 imports merely because the 3.10.0 spike needed them. Official client compatibility must still be reported exactly, including absence/presence of JDK 25 — verify current official `COMPATIBILITY.md`, do not claim support from a successful smoke test alone.
- Task 0.1 is APPROVE; its golden fixture remains untouched except for executing the already-declared real shard case if practical here. Full reusable test-infra belongs to Task 1.2, production wiring to Task 1.1.

## Scope

1. Create `tcs-v2/tc-opensearch/pom.xml` and spike ITs `OpenSearchCompatibilityIT` and `CompositeCursorIT` under `ru.aasmc.tracing.collector.opensearch.spike`. Keep this module standalone for now: do **not** add it to the root `<modules>` or change production `tc-ingester`/`tc-query-api`; run it with `mvn -f tc-opensearch/pom.xml ...` so Task 0.1 reactor files cannot be destabilized. Parent inheritance for compiler/Spotless is fine. Dependencies required only by the spike must be explicit and version-pinned.
2. Use real `opensearchproject/opensearch:3.10.1` Testcontainers. Security may be disabled only for these test containers. Use the official `ApacheHttpClient5Transport`, not deprecated RestClient transport. Do not introduce production configuration yet.
3. Prove compilation with inherited `-Werror`, runtime on Java 25, create/get/bulk/update/delete, deterministic create 409 plus real-time GET/content comparison, CAS with `if_seq_no/if_primary_term`, custom routing and independent Bulk item errors. Include NDJSON/bulk payloads up to the intended initial 5–15 MB bound, not just tiny documents. Inspect every item and demonstrate that HTTP 200 with `errors=true` is not success.
4. Prove `wait_for_active_shards=2` against a real two-data-node cluster with a suitable shard/replica allocation and `index.translog.durability=request`. A one-node wait timeout is not a PASS. Keep cluster sizing bounded and clean up only spike-created containers/networks; never stop the default interactive Compose project.
5. Composite spike: exact unique `trace_id` ordering DESC, correct `after_key` continuation without duplicates/gaps, multiple pages including exact page boundary, and criteria relevant to the planned k-way intersection. Do not use `composite + bucket_selector`; document the source/documentation reason. Verify exact totals/no hidden truncation.
6. PIT spike across multiple aliases with `allow_partial_pit_creation=false`, search_after, strict shard/timeout checks and guaranteed PIT deletion. Exercise deletion/unavailability of an index during reading and prove no partial response is accepted. Reuse/execute golden deferred case `opensearch-partial-shard-failure` if feasible without moving production code; otherwise state precisely why it remains for Task 3.1.
7. Verify `date_nanos`, lowercase fixed-width hex ordering at signed-long boundaries, `dynamic:false` for arbitrary raw JSON while root mapping remains strict, `_source` fidelity, and semantic round-trip of int64 limits, finite/double special values as supported by the current domain JSON, NaN, kvlist and bytes. Do not weaken JSON validity or silently convert types to make the spike pass.
8. Capture `mvn -f tc-opensearch/pom.xml dependency:tree` and multi-release JAR evidence for the actual Jackson stack selected on Java 25. No exclusion may replace either application's or client's JSON stack. Record Java runtime, server/client/image exact versions and any warnings. If the official client gate fails, stop and report BLOCKED with evidence rather than switching transport yourself.

## Additional user-approved starter spike

9. Add `org.opensearch.client:spring-data-opensearch-starter:3.1.5` only to the standalone spike and test it against Spring Boot 4.1.3 with the explicitly selected `opensearch-java` 3.11.0. This starter line officially targets Boot 4.1. Do not use 3.2.x (Boot 4.2) or Spring Data repositories in the proposed adapter design.
10. Prove whether the starter can auto-configure the preferred native `OpenSearchClient` with `ApacheHttpClient5Transport`, without the deprecated RestHighLevelClient/RestClientTransport and without conflicting Elasticsearch auto-configuration. Use a real Boot context and real OpenSearch CRUD call, not just bean presence. Inspect actual transport/mapper beans and document any remaining manual SSL/TLS/timeout/pool configuration required by Task 1.1.
11. Inspect dependency tree and actual JSON mappers: Boot application JSON must remain Jackson 3. Record whether Jackson 2 remains confined to `opensearch-java`; do not claim the starter removes it. Recommend either starter-only auto-configuration plus native client or the already-tested explicit configuration, with concrete complexity/control trade-offs. Do not change ADR or production wiring in this task.

## Verification and report

- Run focused ITs repeatedly enough to catch lifecycle flakes, Spotless, `mvn -f tc-opensearch/pom.xml verify`, and `git diff --check`. All real checks must be green to declare compatibility PASS.
- Save a concise evidence report `agent/orchestration/reports/opensearch-compatibility-spike.md`: DONE/BLOCKED, environment/dependency facts, each required check with actual result, test/container counts, exact commands/test totals, official JDK compatibility caveat, failures/warnings and Go/No-Go recommendation.
- Do not modify root pom, Task 0.1 tests, plan, STATE, Compose, production code, docs/KB; do not commit or mark checkboxes. Report under roughly 100 lines.

Return DONE/BLOCKED, changed files, actual spike results and any blocker.
