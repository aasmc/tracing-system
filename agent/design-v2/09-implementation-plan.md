# 09 — TCS v2: Implementation Plan (Test-Driven, Layer by Layer)

**Related documents:** [01](01-technology-overview.md) · [02](02-high-level-design.md) · [03](03-low-level-design.md) · [04](04-storage-design.md) · [05](05-domain-model.md) · [06](06-use-cases.md) · [07](07-sequence-diagrams.md) · [08](08-er-diagrams.md) · [v1 plan](../design-v1/09-implementation-plan.md)

This plan turns the v2 design into a test-driven implementation. It is a checklist: every step ends with checkboxes that must all be ticked before the next step starts. It reuses the v1 ground rules and the Phase-0 infrastructure that already exists in the repository.

---

## 0. Ground rules

### 0.1 TDD cycle per layer (unchanged from v1)

| Step | Name | Output | Done when |
|---|---|---|---|
| **a** | Design interfaces and their API | Interfaces, records, sealed results, error codes, Javadoc contracts; for REST the OpenAPI document | Reviewed against 03/04/05; compiles; bodies only `throw new UnsupportedOperationException()` |
| **b** | Prepare the test model | Builders, object mothers, scenario data (IdP T1/T2/T3), OTLP record factories | Compiles; reused by the tests of this and higher layers |
| **c** | Write the tests (red) | Tests for every contract of step a | All compile and **fail for the right reason** |
| **d** | Implement (green) | Production code | All tests of the layer and lower layers pass |
| **e** | Refactor and gate | Clean code, updated docs | Gate checklist ticked |

Every production class has its own test class; a failing test is written and run red before the code that makes it pass.

### 0.2 Order

```mermaid
flowchart LR
    P0["Phase 0<br/>Reset to v2,<br/>spike"] --> PS["Phase S<br/>Starter v2"]
    PS --> L1["Phase 1<br/>Domain"]
    L1 --> L2["Phase 2<br/>Data"]
    L2 --> L3["Phase 3<br/>Application"]
    L3 --> L4["Phase 4<br/>Messaging and<br/>scheduling"]
    L4 --> L5["Phase 5<br/>REST API"]
    L5 --> L6["Phase 6<br/>UI"]
    L6 --> L7["Phase 7<br/>E2E, performance,<br/>deployment"]
```

The starter comes first because it defines the wire contract the ingester tests are built from: Phase-S output (real OTLP bytes with headers) becomes the golden input of Phases 3 and 4. Inside each later phase: `tc-ingester` before `tc-query-api` (you can only query what was ingested).

### 0.3 Testing rules (v1 T1–T12, adjusted)

| # | Rule |
|---|---|
| T1 | `tc-domain`: plain JUnit 5 + AssertJ, `*Test`, no Spring, no containers. Every other TCS module: full-context `@SpringBootTest` through the module's variant of `@TcIntegrationTest`, named `*IT`. No slices. |
| T2 | PostgreSQL only through Testcontainers (`postgres:18.7`), schema from the real changelog. |
| T3 | Kafka only through Testcontainers (`apache/kafka:4.2.2`, `auto.create.topics.enable=false`); topics created by `KafkaTopicsFixture`. v2 needs **one** cluster (no foreign cluster). |
| T4 | External HTTP only through WireMock: the OIDC issuer (discovery + JWKS). Vault stubs are no longer needed. |
| T5 | No `@MockitoBean` / `@SpyBean`. Allowed: `MutableClock`, per-class properties. |
| T6 | One context configuration per module. |
| T7 | Containers are JVM singletons. |
| T8 | Isolation through unique data (`TestIds`): every test uses its own trace ids, span ids and attribute values. |
| T9 | Asynchrony awaited with Awaitility, never slept. |
| T10 | Time only from the `Clock` bean; partitions in tests through the production `PartitionRepository`. |
| T11 | `given_when_then` method names, plain-language `@DisplayName` without test ids. |
| T12 | ArchUnit build checks: `tc-domain` framework-free; `ingest.*` never uses `query.*` and vice versa; DDL only in changelogs and the partition functions. |
| T13 | **Starter tests** stay as they are today: plain JUnit + `ApplicationContextRunner`, no broker (unreachable bootstrap server or a recording `KafkaTemplate`). One Testcontainers-based starter → TCS contract test runs in Phase 7. |

### 0.4 Definition of Done (every step)

- [ ] Compiles with `-Werror`; Spotless applied.
- [ ] `mvn verify` green for the module and lower layers.
- [ ] Every test id of the step implemented and green.
- [ ] Line coverage ≥ 85 %, branch ≥ 75 % for the layer; every error code exercised.
- [ ] Javadoc self-contained (no references to design sections, ADRs or plan items).
- [ ] Docs 03/04/05 updated if a contract changed (with a "Deviation" note).

---

## 1. Phase 0 — Reset to v2 and spike

### 1.1 Repository

The v1 reactor is kept frozen in its own directory; v2 is a new reactor next to it, seeded with the v1 parts that carry over.

```text
tracing-system/
├─ tcs-v1/   pom.xml + tc-* — the v1 reactor as left at slice 2d-2b (frozen, builds on its own)
├─ tcs-v2/   pom.xml + tc-* — the v2 reactor (this plan)
├─ otlp-kafka-export-tracing-starter/, opentelemetry-demo/   independent projects (unchanged until Phase S)
└─ agent/design-v1, agent/design-v2
```

- [x] **0-1** The uncommitted v1 work of slice 2d-2b moved into `tcs-v1/` with the rest of v1, still uncommitted; whether to commit it as the final v1 state is the user's decision. v2 does not build on it.
- [x] **0-2** `tcs-v1/`: the root `pom.xml` and all `tc-*` modules moved with `git mv` (history kept); `mvn -f tcs-v1/pom.xml package -DskipTests` builds.
- [x] **0-3** `tcs-v2/pom.xml`: `ru.aasmc:trace-collector:0.1.0-SNAPSHOT`, modules `tc-domain`, `tc-schema-changelog`, `tc-test-infra`, `tc-persistence`, `tc-schema-migrator`, `tc-ingester`, `tc-query-api`. Not carried over: `tc-enricher`, `tc-control-plane`, `tc-maintenance`, `tc-kafka-support`, and the ShedLock and RE2/J versions.
- [x] **0-4** `tc-domain`: empty package plus `DomainArchitectureTest`. The v1 value objects that v2 reuses (`TraceId`, `SpanId`, `Hex`, `SpanKind`, `StatusCode`, `SpanStatus`, `SpanEvent`, `SpanLink`, `TraceFlags`, `EpochNanos`, `AttributeValue`, `Attributes`, `DomainViolationException`, `ViolationCode`) are copied from `tcs-v1` in Phase 1, one at a time and together with their tests, when a v2 test needs them. This keeps the TDD order and avoids carrying v1-only code.
- [x] **0-5** `tc-schema-changelog`: empty master changelog (`databaseChangeLog: []`); the v2 changelogs are written in Phase 2, tests first.
- [x] **0-6** `tc-persistence`: empty package; repositories, their test application and `@PersistenceIT` are added in Phase 2.
- [x] **0-7** `tc-test-infra` copied without the foreign Kafka cluster, `VaultStubs`, the enrichment DLQ, the v1 changelog parameters and the v1 roles (`iac-bootstrap.sql` keeps `tc_owner`, `tc_migrator`, `tc_ingester`, `tc_query`). `TestJwtIssuer` mints `tcs.read` tokens instead of v1 roles. `TestPartitions` is removed; Phase 2 adds it again on top of `PartitionRepository` (2b-3).
- [x] **0-8** `tc-schema-migrator`: application and production `application.yaml` without the v1 parameters; `SchemaMigratorApplicationIT` checks it runs Liquibase as `tc_migrator` acting as `tc_owner`. `MigrationsIT` and `RolesAndGrantsIT` are written again in Phase 2 against the v2 schema.
- [x] **0-9** `tc-ingester`, `tc-query-api`: application skeletons (no `tc-kafka-support`, no Caffeine yet). `CLAUDE.md`, the CI workflow and the READMEs point to `tcs-v2/` and `agent/design-v2`.

### 1.2 Spike: verify the remaining assumptions

- [x] **0-10** `TraceRequestMarshaler` → `ExportTraceServiceRequest.parseFrom`.
- [x] **0-11** `opentelemetry-proto` and its `protobuf-java`.
- [x] **0-12** PgJDBC arrays in `INSERT … SELECT FROM unnest(…)`; 3 000-row batches; time handling.
- [x] **0-13** Locks of partition drop and creation; `lock_timeout` inside a `SECURITY DEFINER` function.
- [x] **0-14** `UNIQUE … INCLUDE` on a partitioned parent; `ON CONFLICT DO NOTHING` without a target.
- [x] **0-15** `#paramName` in `MethodBasedEvaluationContext`; interface-declared annotations.
- [x] **0-16** (added) `ANALYZE` of the partitioned tables as `tc_ingester`.

Results and deviations are in §10.1. The spike was a throw-away Maven project outside the repository (PostgreSQL 18.7 through Testcontainers).

### 1.3 Phase-0 gate

- [x] `mvn verify` green in `tcs-v2` (`DomainArchitectureTest`, the `tc-test-infra` ITs, `SchemaMigratorApplicationIT`).
- [x] Spike results recorded in §10.1; deviations written into 01, 03, 04 (and 06, 07 where they show the changed steps).

---

## 2. Phase S — Starter v2 (`otlp-kafka-export-tracing-starter`)

### 2.1 Step a — API

- [x] **Sa-1** `TraceAttribute` (`@Repeatable`, `searchable`), `TraceAttributes`, `SearchableAttributeKeys`, `OtlpTraceRequestEncoder`, changed `KafkaSpanExporter` constructor, new property `tracing.searchable-attribute-keys` (03 §2).
- [x] **Sa-2** Version `0.1.0-SNAPSHOT`; dependencies per 03 §2.3. The starter is the module `tcs-v2/otlp-kafka-export-tracing-starter` (§10.2).

### 2.2 Step b — Test model

- [x] **Sb-1** `SpanDataFixtures`: spans with every attribute type, events, links, two resources, two scopes, error status (built with `TestSpanData` from `opentelemetry-sdk-testing`).
- [x] **Sb-2** `RecordingKafkaTemplate` (a `KafkaTemplate` subclass over a `MockProducer`) to capture records without a broker.
- [x] **Sb-3** `IdpServiceFixture`: beans with `@TraceAttribute(s)` on classes and interfaces, mirroring UC-12.

### 2.3 Step c — Tests (red)

| Id | Test class | Behaviour |
|---|---|---|
| S-01 | `OtlpTraceRequestEncoderTests` | Decoded request equals the input: ids, times, kind, status, attributes of every type, events, links, dropped counts |
| S-02 | `OtlpTraceRequestEncoderTests` | Two resources → two `ResourceSpans`; two scopes → two `ScopeSpans` |
| S-03 | `KafkaSpanExporterTests` | One record per trace; key = 32 lowercase hex trace id; value decodes |
| S-04 | `KafkaSpanExporterTests` | One `tcs-searchable-attribute` header per searchable key present; none for others; no header when none present |
| S-05 | `KafkaSpanExporterTests` | Send failure and partial failure fail the result with one warning per batch; shutdown flushes and closes the producer once and rejects later exports |
| S-06 | `SearchableAttributeKeysTests` | Initial keys; added keys; concurrent adds |
| S-07 | `TraceAttributeInterceptorTests` | Single `@TraceAttribute` on the return value (existing behaviour) |
| S-08 | `TraceAttributeInterceptorTests` | `@TraceAttributes` container and the repeated form give the same attributes |
| S-09 | `TraceAttributeInterceptorTests` | Arguments by name, `#p0`, `#a0`, `#args`, `#result`; repeated calls with different arguments and results each get their own values (only parsed expressions are cached) |
| S-10 | `TraceAttributeInterceptorTests` | `void` / `null` result: argument expressions applied, result expressions skipped without WARN |
| S-11 | `TraceAttributeInterceptorTests` | Typed values: string, enum, boolean, int/long, float/double, other objects |
| S-12 | `TraceAttributeInterceptorTests` | Evaluation error logged, not thrown; an unparsable expression is logged once and skipped; other attributes still set; method result returned |
| S-13 | `TraceAttributeInterceptorTests` | Method throws: no attributes, exception unchanged |
| S-14 | `TraceAttributeInterceptorTests` | `searchable = false` sets the attribute but does not register the key |
| S-15 | `TraceAttributeInterceptorTests` | Annotation declared on an interface method is applied, with JDK and CGLIB proxies, in a Boot context with and without AspectJ on the classpath |
| S-16 | `OtlpKafkaTracingAutoConfigurationTests` | Exporter and advisor registered; producer defaults incl. `max.block.ms`; baggage tag fields and configured keys are searchable; export disabled keeps the advisor; user beans win; with Boot's tracing auto-configuration, Boot's batch span processor feeds the exporter |
| S-17 | `OtlpKafkaTracingEnvironmentListenerTests` | Boot's OTLP export off and sampling copied while exporting; explicit properties win; nothing when disabled; added once |

### 2.4 Steps d, e

- [x] **Sd-1** Implement; `TraceMessage`, `TraceMessageMapper` and their tests are not carried over.
- [x] **Sd-2** `mvn install`; update `opentelemetry-demo` to `0.1.0-SNAPSHOT` and add the IdP demo endpoints (03 §2.10); `./mvnw test` green.
- [x] **Se-1** Gate: S-01…S-17 green; README of the starter describes the wire contract and the annotation forms; `CLAUDE.md` starter section updated.

---

## 3. Phase 1 — Domain (`tc-domain`)

### 3.1 Step a — API

- [x] **1a-1** Types of 05 §3–§4 with Javadoc contracts: `TraceId`, `SpanId`, `EpochNanos`, `AttributeValue`, `Attributes`, `Span`, `Resource`, `ResourceHash`, `InstrumentationScope`, `SearchableKeys`, `IndexedValues`, `RetentionWindow`, `TraceSummary`, `BusinessOperationDefinition`, `KeyValue`, `Correlation`, `WalkStart`, `WalkLimits`, `CorrelationLookup`, `OperationLinker`, `BusinessOperation`, `ViolationCode` values.

### 3.2 Step b — Test model (`tc-domain` test-jar, `…testmodel.domain`)

- [x] **1b-1** `SpanBuilder`, `AttributesBuilder` (adapted from v1), `TestTime`.
- [x] **1b-2** `IdpScenario`: T1, T2, T3 with the values of 06 §4, plus orderings (T3 before T2, T1 expired).
- [x] **1b-3** `InMemoryCorrelationLookup`: a fake port over a list of `Correlation`s, with an option to return rows in shuffled order and to count calls.

### 3.3 Step c — Tests (red)

| Id | Test class | Behaviour |
|---|---|---|
| D-01 | `TraceIdTest`, `SpanIdTest` | Bytes/hex round trips; length, case, all-zero rejection; UUID mapping |
| D-02 | `SpanTest` | `end < start` rejected; duration; root detection |
| D-03 | `IndexedValuesTest` | Canonical forms for every type; arrays flattened one level; kvlist/bytes skipped; too-long values dropped |
| D-04 | `SearchableKeysTest` | Union of declared and configured keys; empty inputs |
| D-05 | `RetentionWindowTest` | Expiry boundary aligned to the width grid; drop boundary; cover-until; future tolerance |
| D-06 | `RetentionWindowTest` | Property: for many `now` values and widths, every droppable partition ends at or before the expiry boundary |
| D-07 | `RetentionWindowTest` | Invalid configurations rejected (non-positive durations, tolerance ≥ ahead, window < width) |
| D-08 | `ResourceHashTest` | Deterministic; schema URL changes the hash; equal bytes equal hash |
| D-09 | `ResourceTest` | `serviceName` from attributes, default `unknown_service` |
| D-10 | `TraceSummaryTest` | Root = earliest parentless span; partial trace fallback; counts, services, start/end; order-independent (permutations) |
| D-11 | `BusinessOperationDefinitionTest` | Name/keys validation; primary key |
| D-12 | `OperationLinkerTest` | IdP from `as-777`, from the code, from T1, from T3 → {T1, T2, T3} |
| D-13 | `OperationLinkerTest` | Result independent of lookup row order and of which traces exist yet (T3 without T2 → {T3} from the code) |
| D-14 | `OperationLinkerTest` | Only the definition's keys are followed; two definitions sharing a key do not mix |
| D-15 | `OperationLinkerTest` | Cycles terminate; hub value truncated at `maxTraces`; `maxRounds` truncation |
| D-16 | `OperationLinkerTest` | Foreign key in `FromValue` rejected; trace without values → empty operation |
| D-17 | `OperationLinkerTest` | Each round queries only new values and new traces (call counting) |
| D-18 | `DomainArchitectureTest` | Kept: no framework dependencies |

### 3.4 Steps d, e

- [x] **1d-1** Implement.
- [x] **1e-1** Gate: D-01…D-18 green; 05 matches the code.

---

## 4. Phase 2 — Data

### 4.1 Step a — API

- [x] **2a-1** Changelogs `001-data-tables.sql`, `002-partition-functions.sql`, `900-grants.sql` (04 §4) — written after their tests are red.
- [x] **2a-2** Repository interfaces in `tc-persistence`: `SpanBatchWriter` (`write(IngestBatch)`), `PartitionRepository` (`tryLock`, `ensure`, `dropEndingBefore`, `deleteResourcesLastSeenBefore`, `analyzeTables`, `coveredUntil`), `TraceReader` (`spans`, `resources`, `tracesContainingSpan`), `AttributeSearchRepository` (`matchingTraces`), `TraceSummaryRepository` (`summaries`), `AttributeKeyRepository` (`keysSeen`), `TraceAttributeLinks implements CorrelationLookup`.
- [x] **2a-3** Row records: `ResourceRow`, `SpanRow`, `AttributeRow`, `IngestBatch`.

### 4.2 Step b — Test model (`tc-persistence` test-jar, `…testmodel.db`)

- [x] **2b-1** `IngestBatchBuilder` for tests (rows from domain `Span`s with chosen `received_at`).
- [x] **2b-2** `JdbcProbe` additions: `spanCount(traceId)`, `attributeRows(traceId)`, `partitions(parent)`, `resource(hash)`, `explain(sql, params)`.
- [x] **2b-3** `TestPartitions` delegating to `PartitionRepository.ensure`.

### 4.3 Step c — Tests (red)

| Id | Test class | Behaviour |
|---|---|---|
| P-01 | `MigrationsIT` | Changelog applies to an empty schema; re-run is a no-op; grants re-apply on change |
| P-02 | `RolesAndGrantsIT` | `tc_ingester` may insert data and execute the four functions, may not select spans, drop tables or delete resources directly; `tc_query` may only select; `PUBLIC` executes nothing |
| P-03 | `PartitionRepositoryIT` | `ensure` creates aligned partitions for both parents up to the bound, is idempotent, continues after a width change without overlap, records `data_partition` rows; completes while another transaction reads the parent or holds an open insert; recreates a partition whose table was dropped by hand, and fills a gap without overlapping its neighbours |
| P-04 | `PartitionRepositoryIT` | `dropEndingBefore` drops exactly the partitions ending at or before the bound; returns the count; respects the lock timeout (a concurrent open transaction holding a lock on the parent → `55P03` within the timeout) |
| P-05 | `PartitionRepositoryIT` | Advisory lock: two concurrent `tryLock` in two transactions → exactly one true |
| P-06 | `PartitionRepositoryIT` | `deleteResourcesLastSeenBefore` deletes only older resources; `analyzeTables` as `tc_ingester` leaves statistics for the parents and every partition |
| P-07 | `SpanBatchWriterIT` | Writes resources, spans, attribute rows; values round-trip (ids, times, JSON with every attribute type) |
| P-08 | `SpanBatchWriterIT` | Same batch twice → no new rows; resource `last_seen_at` never moves backwards |
| P-09 | `SpanBatchWriterIT` | Row without a partition → `23514` surfaced as a typed exception |
| P-10 | `SpanBatchWriterIT` | Session time zone is UTC regardless of the JVM zone (run on a non-UTC JVM) |
| P-11 | `TraceReaderIT` | Trace by id across several partitions, ordered; limit; resources by hash |
| P-12 | `TraceReaderIT` | Span by id; several traces with the same span id |
| P-13 | `AttributeSearchRepositoryIT` | AND of criteria across different spans of a trace; time range; cursor pages without gaps or duplicates |
| P-14 | `AttributeSearchRepositoryIT` | `EXPLAIN` uses `trace_attribute_uk` and prunes partitions below `received_from` |
| P-15 | `TraceSummaryRepositoryIT` | SQL summaries equal `TraceSummary.of` for the same spans (incl. partial traces) |
| P-16 | `AttributeKeyRepositoryIT` | Distinct keys via the skip scan |
| P-17 | `TraceAttributeLinksIT` | `tracesWith` and `valuesOf` return the IdP rows; `OperationLinker` over the real port gives {T1, T2, T3} |
| P-18 | `EncodingsIT` | `TraceId` ↔ `uuid`, `SpanId` ↔ signed `bigint`, JSON number forms (`3` vs `3.0`, int64 extremes) survive jsonb |

### 4.4 Steps d, e

- [x] **2d-1** Changelogs and grants (P-01, P-02).
- [x] **2d-2** Partition functions and repository (P-03…P-06).
- [x] **2d-3** Writer (P-07…P-10).
- [x] **2d-4** Readers and links (P-11…P-18).
- [x] **2e-1** Gate: P-01…P-18 green; 04 matches the code; `tc-schema-migrator` creates the first partitions after migration (P-01 extension).

---

## 5. Phase 3 — Application

### 5.1 Step a — API

- [x] **3a-1** `tc-ingester`: `OtlpRecordDecoder`, `IngestBatchBuilder`, `ResourceWriteCache`, `IngestService`, `DeadLetterPublisher` (interface level), `IngesterProperties`.
- [x] **3a-2** `tc-query-api`: `TraceAssembler`, `AttributeSearch` (+ `SearchCriteria`, `Cursor`), `BusinessOperationService`, `BusinessOperationProperties`, `QueryProperties`.

### 5.2 Step b — Test model

- [x] **3b-1** `OtlpRecords`: builds Kafka records (`ConsumerRecord<String, byte[]>`) from the starter's real encoder output (Phase S), with headers and timestamps; golden files for one IdP record per service, regenerated when the starter version changes (a diff fails the build).
- [x] **3b-2** Invalid record factory: garbage bytes, v1 JSON, 15-byte trace id, zero span id, `end < start`.

### 5.3 Step c — Tests (red)

| Id | Test class | Behaviour |
|---|---|---|
| A-01 | `OtlpRecordDecoderIT` | Golden records decode; invalid records rejected with the right reason; empty request accepted |
| A-02 | `IngestBatchBuilderIT` | Only header ∪ configured keys indexed; value length and per-span caps; resource hash and service name; in-batch dedup |
| A-03 | `IngestServiceIT` | Batch of IdP records → rows; expired records skipped and counted; future records to the DLQ |
| A-04 | `IngestServiceIT` | Poison record → DLQ with headers, rest written |
| A-05 | `IngestServiceIT` | DLQ unavailable → the whole batch fails (nothing written) |
| A-06 | `ResourceWriteCacheIT` | Refresh by record time; entry recorded only after commit (rollback → re-written next time) |
| A-07 | `PartitionMaintainerIT` | One run creates and drops by the `MutableClock`; only one of two concurrent runs works; lock timeout leaves state unchanged |
| A-08 | `TraceAssemblerIT` | `TraceView` for T2 incl. resources, typed attributes, events, links; not found; truncation |
| A-09 | `AttributeSearchIT` | Criteria parsing, clamping with warning, cursor round trip, limits, `NO_CRITERIA` / `TOO_MANY_CRITERIA` |
| A-10 | `BusinessOperationServiceIT` | IdP operation from a value and from a trace; operations of a trace over several definitions; truncation flags; unknown definition / foreign key |
| A-11 | `BusinessOperationPropertiesIT` | Invalid definitions fail context start-up (duplicate names, empty keys, duplicate keys) |
| A-12 | `QueryTimeoutIT` | A query exceeding `statement-timeout` maps to `QueryTimeoutException` |

### 5.4 Steps d, e

- [x] **3d-1** Ingester services (A-01…A-07). **3d-2** Query services (A-08…A-12).
- [x] **3e-1** Gate.

---

## 6. Phase 4 — Messaging and scheduling

### 6.1 Steps a, b

- [x] **4a-1** `IngesterKafkaConfiguration` (batch container, `AckMode.BATCH`, `DefaultErrorHandler` with exponential back-off), `OtlpRecordListener`, scheduler for `PartitionMaintainer`, start-up ordering (maintainer before the container).
- [x] **4b-1** `KafkaProbe` helpers for producing golden records with headers and reading committed offsets; `KafkaTopicsFixture` creates `otlp-traces` and `otlp-traces.dlq`.

### 6.2 Step c — Tests (red)

| Id | Test class | Behaviour |
|---|---|---|
| M-01 | `OtlpRecordListenerIT` | Records produced to `otlp-traces` become rows; offsets committed after the rows exist |
| M-02 | `OtlpRecordListenerIT` | Poison record lands in the DLQ; consumption continues |
| M-03 | `ReplayIT` | Reset the group to the beginning → no new rows |
| M-04 | `PostgresOutageIT` | Database unavailable (container paused) → no offsets committed, lag grows; resumed → rows written once |
| M-05 | `MissingPartitionIT` | Partitions dropped manually → the listener recreates them and the batch succeeds |
| M-06 | `StartupIT` | Fresh schema without partitions → maintainer runs before the first poll |
| M-07 | `SchedulerIT` | Advancing the clock by one width triggers create/drop on the next run |
| M-08 | `SelfTracingIT` | The ingester exports no spans (`otlp-traces` receives nothing from TCS itself) |

### 6.3 Steps d, e

- [x] **4d-1** Implement. **4e-1** Gate incl. 10 flake-free CI runs of the M tests.

---

## 7. Phase 5 — REST API (`tc-query-api`)

- [x] **5a-1** OpenAPI document (`/api/v2`), DTOs (03 §4.4), ProblemDetail catalogue (03 §4.11), security (scope `tcs.read`).
- [x] **5b-1** `TestJwtIssuer` tokens with and without `tcs.read`; seeded IdP data through the Phase-2 writer.

| Id | Test class | Behaviour |
|---|---|---|
| R-01 | `TraceControllerIT` | `GET /traces/{id}` 200 / 400 / 404; JSON shape matches 06 UC-05 |
| R-02 | `SpanControllerIT` | `GET /spans/{id}` 0, 1, n matches |
| R-03 | `SearchControllerIT` | `attr.*` parsing (keys with dots), paging via `nextCursor`, `Warning` header on clamping, errors |
| R-04 | `AttributeKeysControllerIT` | Keys list; cache TTL with `MutableClock` |
| R-05 | `BusinessOperationControllerIT` | Definitions list with `seenInWindow`; operation by value; operations of a trace; 400/404 codes |
| R-06 | `SecurityIT` | 401 without token, 403 without scope, health public, CORS |
| R-07 | `ProblemDetailIT` | Every error code of 03 §4.11 has a test path, incl. `503 QUERY_TIMEOUT` |
| R-08 | `OpenApiIT` | `/v3/api-docs` matches the committed document (diff fails) |
| R-09 | `ReplicaFallbackIT` | Replica datasource down → primary used |

- [x] **5d-1** Implement. **5e-1** Gate.

---

## 8. Phase 6 — UI (`tc-ui`)

- [x] **6a-1** Routes and components (03 §6); API client generated from the committed OpenAPI document.
- [x] **6b-1** Mock Service Worker handlers serving the R-tests' JSON fixtures.
- [x] **6c-1** Tests (Vitest + Testing Library; Playwright for journeys), red first:

| Id | Behaviour |
|---|---|
| U-01 | Search box routes 32-hex to the trace, 16-hex to the span lookup, rejects other input |
| U-02 | Attribute criteria form with key autocomplete; results table with "Load more" |
| U-03 | Waterfall: depth from parent ids, partial-trace banner, span highlight from `?span=` |
| U-04 | Span details drawer: typed attributes, events, links, resource |
| U-05 | Business operation chips on the trace page; timeline page with linking values and truncation banner |
| U-06 | OIDC login, silent renew, 403 page, 503 message |

- [x] **6d-1** Implement. **6e-1** Gate: Lighthouse accessibility ≥ 90; bundle < 300 KB gzip.

---

## 9. Phase 7 — E2E, performance, deployment

### 7-0. Complete Docker Compose live demo and README

- [x] **7-0a APIs/deployment contracts:** split the existing independent `opentelemetry-demo` into exactly three executable business modules — `idp-service` (public three-step login), `account-service` (credentials/OTP), `audit-service` (security events/token audit). Use the real v2 starter in each. T1 first-factor → account → audit, T2 second-factor → account → audit, T3 token exchange → audit; downstream RestClient calls propagate W3C context. Reuse `idp.login` keys `idp.auth_session_id` (T1/T2) and SHA-256 `oauth.authorization_code` (T2/T3); add searchable `user_id`, `client_id`, `auth.factor` and non-indexed `otp.attempt`. Never trace/log raw passwords, OTP, codes or tokens.
- [x] **7-0b Test model:** deterministic synthetic users/workflow builder, in-memory span capture, WireMock downstream `traceparent`/timeout fixtures, deterministic load-generator transport, Compose/live API/Keycloak helpers. Convert existing demo tests to constructor injection and Russian comments/DisplayName.
- [x] **7-0c Tests red first:** L-01…L-12 below; record red reasons. MockMvc/jsdom/MSW tests do not replace live Compose proof.
- [x] **7-0d Implementation:** parameterized JVM Dockerfiles (including starter + parent POM), root `docker-compose.yml`, `.env.example`, PostgreSQL role bootstrap, Kafka topic init, Keycloak realm/users, continuous business-load generator and live verifier. Publish only loopback UI `8080`, query API `8081`, IdP `8082`, Keycloak `9080`; no database/Kafka/account/audit ports. Health-gated order: PostgreSQL → migrator exits 0; Kafka → topics exit 0; Keycloak → users exit 0; then ingester/query/UI/demo/load. Demo ingester concurrency 3, bounded JVM/container resources, least-privilege roles and no Docker socket mounts.
- [x] **7-0e Review/acceptance:** independent cold review, corrections/re-review, acceptor, three consecutive clean live smoke runs, full TCS/demo/UI builds, plan/state/KB updates and separate commits. The nested `opentelemetry-demo` git repository is committed at a compatible SHA recorded by the root project.

| Id | Required proof |
|---|---|
| L-01 | Full idp-service three-step flow, failures, hashed code and typed annotation attributes |
| L-02 | account-service password/OTP behaviour and annotations |
| L-03 | audit-service events, annotations and bounded state |
| L-04 | Each business service discovers the real KafkaSpanExporter with correct service.name |
| L-05 | WireMock proves distributed traceparent propagation; timeout/error mapping works |
| L-06 | Generator executes complete workflows with bounded concurrency/retries, deterministic seed, scenario mix, jitter and graceful/finite shutdown |
| L-07 | Static Compose contract: exactly three business services, health/dependencies, no unneeded published ports or committed secrets |
| L-08 | Live `idp.login` lookup returns exactly three traces with expected services/attributes |
| L-09 | Real Playwright journey via Keycloak and the real UI: login, search, three timeline bars, traces/drawer, searchable vs non-indexed attributes |
| L-10 | Unique poison record reaches real DLQ with UNDECODABLE/source headers/original bytes; ingestion continues and dead_letter metric increases |
| L-11 | PostgreSQL pause creates lag/no newly visible operation; trap always unpauses; recovery exposes exactly three traces without duplicate span identities |
| L-12 | JWT/CORS 200/401/403 paths, secret log/attribute scan, five-minute finite-load/no-OOM/no-restart/bounded-lag check; not a profile-M benchmark claim |

**Load profile:** default one business operation/s, two workers, 50 synthetic users, jitter and bounded in-flight work; 80 % successful login, 10 % bounded invalid-OTP workflow, 5 % corrected bad-password workflow, 5 % expired/invalid step workflow. `LOAD_RATE`, `LOAD_WORKERS`, `LOAD_USERS`, `LOAD_DURATION`, `LOAD_SEED`; business 4xx are not blindly retried, ambiguous single-use steps abandon the workflow safely.

**README deliverable:** root `README.md` plus demo guide: architecture/call graph, prerequisites/resources/ports, `.env` setup, cold start/health/migrator checks, Keycloak demo/noaccess login, guided UI operation journey, generator controls/logs/finite runs, API token examples, smoke/Playwright/DLQ/outage commands, development builds (starter + parent), database/Kafka/DLQ diagnostics, security/demo-only limitations, retention/restart behaviour and `down` vs `down -v`. `03-low-level-design.md` and `CLAUDE.md` are updated to the actual three-module commands. Acceptance starts from a clean `down -v --remove-orphans` and does not mark Phase 6 accepted prematurely.

- [ ] **7-1** `IdpLoginE2EIT` (Testcontainers Kafka + PostgreSQL, the demo app with the real starter, ingester and query API): three demo requests → `GET /business-operations/idp.login?key=idp.auth_session_id&value=…` returns three traces. Covers the starter → TCS contract (T13).
- [ ] **7-2** `CollectorCompatibilityE2EIT`: an OTel Collector container with `kafkareceiver` (`topics: [otlp-traces]`, `encoding: otlp_proto`) and a `debug` exporter reads the starter's records without errors (verifies 01 §3.2).
- [ ] **7-3** Retention drill: run with window 5 min, width 1 min; data disappears on schedule; no insert errors at the boundary.
- [ ] **7-4** Failover drill (B7 of 04 §10).
- [ ] **7-5** Benchmark B1…B6 at profile M; replace the assumptions in 02 §10 and 04 §9 with measurements.
- [ ] **7-6** Helm chart: ingester, query API, UI, migrator job; topic creation requests for the platform team (02 §7); Grafana dashboard and alerts (02 §11.5); runbook (DLQ handling, replay, partition alerts).

---

## 10. Results

### 10.1 Phase 0 (2026-11-28)

**Layout as built.** See §1.1. `tcs-v2` builds with `mvn verify` in about 25 s: `DomainArchitectureTest`; `TcContainersIT`, `KafkaContainersIT`, `WireMockIT`, `MutableClockIT` in `tc-test-infra`; `SchemaMigratorApplicationIT`.

**Spike results.**

| Item | Result |
|---|---|
| 0-10 | **Confirmed.** `TraceRequestMarshaler.create(spans)` + `writeBinaryTo` (OpenTelemetry 1.62.0) produce bytes that `ExportTraceServiceRequest.parseFrom` (opentelemetry-proto 1.11.1-alpha) decodes with every field equal: ids, trace state, kind, nanosecond times, status code and message, attributes of all eight types (incl. `Long.MAX_VALUE`, `NaN` in a double array), events, links, scope name/version/attributes, resource schema URL. The same bytes parse as `TracesData`. `getBinarySerializedSize()` equals the written length. `create` **groups by resource, then by scope** (3 spans of 2 resources and 2 scopes → 2 `ResourceSpans` with 2 and 1 `ScopeSpans`). Dropped counts are total − recorded (`dropped_attributes_count = 2` for 8 recorded of 10). `Span.flags` is `0x101` for a sampled span with a local parent: the low byte holds the W3C flags, bit `0x100` says "is-remote is known". An empty payload parses as an empty request. |
| 0-11 | **Confirmed, no pin needed.** `opentelemetry-proto` 1.11.1-alpha depends on `protobuf-java` 4.36.2, the version Spring Boot 4.1.3 manages through `protobuf-bom`. Only the `opentelemetry-proto` version is pinned in the parent POM (Phase 3). |
| 0-12 | **Confirmed.** Arrays bind through `NamedParameterJdbcTemplate` with an `AbstractSqlTypeValue` that calls `Connection.createArrayOf` (`timestamptz` with `OffsetDateTime`, `uuid`, `int8`, `int4`, `int2`, `text`; JSON as `text[]` cast to `jsonb[]`); `:x::type[]` casts are parsed correctly. A 3 000-span batch (21 columns) takes ≈ 29 ms against a local container. jsonb keeps `9223372036854775807` exactly and `3.0` as written. **Deviation:** a bound timestamp with nanoseconds is *rounded* to microseconds (`.118456789` → `.118457`), so the ingester truncates explicitly (04 §5.1). **Deviation:** `options=-c TimeZone=UTC` in the JDBC URL has no effect, because PgJDBC sends the JVM's zone at connection start; `SET TIME ZONE 'UTC'` in `connection-init-sql` works (04 §5.1). |
| 0-13 | **Confirmed, with a change.** `set_config('lock_timeout', …, true)` inside the `SECURITY DEFINER` function applies to its `DROP TABLE`: with a reader holding `ACCESS SHARE` on the parent, the drop fails with `55P03` after the timeout (≈ 505 ms for 500 ms); an open insert transaction blocks it the same way. The drop holds `ACCESS EXCLUSIVE` on **both** parents until the calling transaction commits, and the timeout stays set until then. **Deviation:** `CREATE TABLE … PARTITION OF` also takes `ACCESS EXCLUSIVE` on the parent and timed out next to a reader and next to an open insert; `CREATE TABLE (LIKE …)` + `ATTACH PARTITION` blocked in neither case. `tc.ensure_partitions` uses create + attach (04 §4.2, §7.5); the maintainer commits ensure, drop, and cleanup separately (03 §3.10). |
| 0-14 | **Confirmed.** `UNIQUE (…) INCLUDE (start_time)` on the parent creates a matching unique index on every partition. `ON CONFLICT DO NOTHING` without a target skips rows that exist and duplicates inside the same statement (2 identical attribute rows → 1 inserted). Rows go to the partition of their `received_at`. A row without a partition fails with SQLSTATE `23514` (`no partition of relation "span" found for row`), which Spring translates to `DataIntegrityViolationException`, as for every `23xxx`. The listener therefore checks the SQLSTATE (03 §3.10). |
| 0-15 | **Partly refuted.** `MethodBasedEvaluationContext` resolves `#clientId`, `#p1`, `#a0`, and the added `#args` and `#result`, for JDK and CGLIB proxies (`-parameters` is set by the Boot parent). `findMergedRepeatableAnnotations` returns both forms in declaration order. But an AspectJ `@annotation(TraceAttribute) \|\| @annotation(TraceAttributes)` pointcut **does not match** an annotation declared only on an interface method (JDK and CGLIB). An advisor with `AnnotationMatchingPointcut(null, …, true)` (`checkInherited`) for both annotations matches all three cases. **Deviation:** the starter registers `TraceAttributeInterceptor` as an infrastructure-role `DefaultPointcutAdvisor` instead of an `@Aspect` (01 §5, 03 §2.6, §2.8). S-15 proves it inside a Boot context. |
| 0-16 | **New finding.** As `tc_ingester`, `ANALYZE tc.span, tc.trace_attribute` does nothing: PostgreSQL warns `permission denied to analyze "span", skipping it`, and no error reaches JDBC. `GRANT MAINTAIN` on the parents analyzes the parents but skips every partition with the same warning. Because autovacuum, and with it auto-analyze, is off for partitions, they would never get statistics. **Deviation:** new `SECURITY DEFINER` function `tc.analyze_data_tables()` (04 §4.2), executable by `tc_ingester`; called as the owner, it fills statistics for parents and partitions. |

**Other decisions.**

- **Starter location for Phase S** (agreed): `tcs-v2/otlp-kafka-export-tracing-starter`, a reactor module; see §10.2.

### 10.2 Phase S (2026-11-28)

**As built.**
- **Module.** `tcs-v2/otlp-kafka-export-tracing-starter` (`ru.aasmc:otlp-kafka-export-tracing-starter:0.1.0-SNAPSHOT`) is a module of the v2 reactor. It inherits the reactor's parent POM: `-Werror`, Spotless, JaCoCo, and the Boot 4.1.3 BOM. It depends on no TCS module. The v1 starter in `otlp-kafka-export-tracing-starter/` is untouched and no longer used.
- **Dependencies.**
  - Added: `opentelemetry-exporter-otlp-common`. In test scope: `opentelemetry-sdk-testing`, `opentelemetry-proto` (version pinned in the parent), and `aspectjweaver`, so the advisor is tested with and without AspectJ.
  - Removed: `jackson-databind` and the compile-scope `aspectjweaver`.
- **Classes.** `OtlpTraceRequestEncoder`, `KafkaSpanExporter`, `SearchableAttributeKeys`, `TraceAttribute`/`TraceAttributes`, `TraceAttributeInterceptor` with the advisor bean, `OtlpKafkaTracingAutoConfiguration`. `OtlpKafkaTracingProperties` and `OtlpKafkaTracingEnvironmentListener` are carried over with the new property and Javadoc.
- **Tests.** 37 starter tests (S-01…S-17). The tests written before the code were all red first. Coverage: line 95.7 %, branch 94.4 %.
- **Demo.** `opentelemetry-demo` uses 0.1.0-SNAPSHOT. `IdpLoginService` and `IdpLoginController` serve `POST /demo/login/{first-factor,second-factor,token}` and hash the authorization code. `IdpLoginTests` runs the three requests through the full Boot context and checks the attributes on each request's server span, using an in-memory span processor next to the Kafka one. Both demo tests pass.
- **Wire contract and annotation forms.** Documented in the starter's `README.md`.

**Deviations.**
- **S-08** no longer claims declaration order: span attributes are a map, so order is not observable. Duplicate keys are not a supported use.
- **S-17 is new.** The environment listener had no test class of its own.
- **`RecordingKafkaTemplate`** is a `KafkaTemplate` over spring-kafka's `MockProducerFactory` with a non-auto-completing `MockProducer`. Tests decide when sends succeed or fail, and the template counts flushes.
- **Fixture types are public.** With a `FilteredClassLoader` (the no-AspectJ case), CGLIB cannot subclass package-private classes.
- **Consumers need the reactor POM.** The published POM names `ru.aasmc:trace-collector` as parent, so it must be installed or deployed together with the starter (`mvn install -pl otlp-kafka-export-tracing-starter -am`).

**Review addendum (subagent review of Phase S, fixed before hand-over).**
1. **Boot's processor won.** Spring Boot's `OpenTelemetryTracingAutoConfiguration` registers its `BatchSpanProcessor` first, so the starter's processor never existed in a real application, and the starter's batching properties had no effect.
   - The starter now registers only the exporter. Batching uses Boot's `management.opentelemetry.tracing.export.*`.
   - A new S-16 case runs with Boot's tracing auto-configurations and shows that a finished span becomes a record.
2. **Unparsable expressions.** A SpEL expression that could not be parsed threw to the caller after the method had run. It is now logged once and skipped (S-12).
3. **Unreachable broker.** A send waited up to Kafka's default `max.block.ms` of 60 s on the single export thread. The default is now 5 s and can be configured.
4. **Producer lifecycle.** The producer factory was a `SmartLifecycle` bean, so Spring stopped it before the last export, and it re-created producers during shutdown. The exporter now owns the producer and closes it in `shutdown()`. In a demo run against a dead broker, one producer is created, flushed, then closed.
5. **Logging.** There is one WARN per failed batch with the count and the cause; per-trace details are at DEBUG.
6. **Fail fast.** The exporter encodes an empty request at construction, and a `LinkageError` during an export fails that export. The README states the OpenTelemetry version-alignment requirement.
7. **Registry lookup.** The interceptor resolves the key registry once (`SingletonSupplier`).
8. **Property namespace.** Spring Boot 4 deprecates `management.otlp.tracing.*`, the starter's old main switch, at level `error`. The properties moved to `tcs.tracing.*` (03 §2.7), and the starter's own sampling property was replaced by a default for Boot's.
9. **Smaller fixes.** Docs and comments, test names without history, the demo returns 400 for an unknown session or code, and the demo is on Boot 4.1.3.

### 10.3 Phase 1 (2026-11-28)

**As built.**

- **Classes.** All types of 05 §3–§4 in `ru.aasmc.tracing.collector.domain` (`trace`, `attribute`, `retention`, `operation`), plus `DomainViolationException` and `ViolationCode`. The v1 value objects were copied with their tests as the v2 tests needed them (0-4).
- **Tests.** 145 tests, D-01…D-18, plain JUnit 5 + AssertJ; the test model (`SpanBuilder`, `AttributesBuilder`, `TestTime`, `IdpScenario`, `InMemoryCorrelationLookup`, `Permutations`, `DomainIds`, `Violations`) is in the test-jar. Coverage: line 96.4 %, branch 95.6 %.
- **Doc deviations (written into 05 with a "Deviation (Phase 1)" note).** Keys are plain `String`s (no `AttributeKey`); span flags are the OTLP `int` (no `TraceFlags`); `AttributeCriterion` comes with the search use case in Phase 3; `null` arguments throw `NullPointerException`, `DomainViolationException` is reserved for broken rules; `KeyValueListValue` holds an `Attributes`; `ResourceHash` hashes a length-prefixed encoding; a span that is its own parent is rejected; partition bounds count from `GRID_ORIGIN`.

**Review addendum (subagent review of Phase 1, fixed before hand-over).**

1. **`dropBoundary` cap kept, docs corrected.** The code caps the drop boundary at the expiry boundary; the reviewer proposed dropping the cap and keeping the docs' unclamped formula. Rejected: the cap is what protects a partition created with an earlier width, whose end need not fall on the current width's grid — without it such a partition could be dropped while it still accepts records (the "earlier width" test fails). Instead 05 §3.5, 03 §3.10, 04 §7.2, 06 (UC-04) and 07 (SD-04) now show the capped semantics (`drop boundary = min(now − window − grace, expiry boundary)` = 09:40 in the worked example, resource delete bound 09:30).
2. **D-06 property strengthened.** The property test also checks partitions of every other width in the matrix: a droppable partition end (a grid point of any earlier width not after `dropBoundary`) never lies after the expiry boundary.
3. **`EmptyValue` documented.** 05 §3.3 lists it and §3.4 maps it to no indexed forms; the length cap is stated in Unicode code points.
4. **`RetentionWindow` invariants.** 05 §3.5 now lists the whole-microseconds `partitionWidth` rule.
5. **Walk pseudocode.** 03's `link` pseudocode now reads the start trace's values first and counts the start trace only when it carries the definition's values, matching `OperationLinker` and D-16.
6. **Smaller contract notes in 05.** `WalkLimits.maxTraces < Integer.MAX_VALUE` (one more trace is looked up to detect the limit); `Resource.serviceName()` falls back to `unknown_service` for a missing, empty or non-string `service.name`.
7. **Maintainer configuration.** 03 §3.10 no longer calls `dropLockTimeout`/`resourceRefreshInterval` on `RetentionWindow`; a note states they come from the maintainer's `tcs.retention.*` configuration.
8. **`Span` null checks.** All components are now `requireNonNull`-checked in the compact constructor.
9. **`BytesValue.equals`.** Reads the field directly instead of the cloning accessor.

### 10.4 Phase 2 (2026-12-02)

**As built.**

- **Changelogs.** `001-data-tables.sql`, `002-partition-functions.sql`, `900-grants.sql` per 04 §4 (create+attach ensure, `set_config` lock timeout, `tc.analyze_data_tables()`, column-level `UPDATE (last_seen_at)` grant, `runOnChange` grants). The migrator creates the first partitions after migrating (`tcs.retention.*` settings, an `ApplicationRunner` calling `tc.ensure_partitions`).
- **Adapters.** `JdbcPartitionRepository`, `JdbcSpanBatchWriter` (one `INSERT … SELECT FROM unnest(…)` per table, `ON CONFLICT DO NOTHING`, monotonic `last_seen_at` upsert, timestamps in arrays as explicit UTC text — PgJDBC renders `Timestamp` arrays in the JVM zone, caught by P-10), `JdbcTraceReader`, `JdbcAttributeSearchRepository` (two overloads, keyset cursor), `JdbcTraceSummaryRepository` (04 §8.4 + unsigned span-id tiebreak), `JdbcAttributeKeyRepository` (recursive skip scan), `JdbcTraceAttributeLinks` (ordered by id). All SQL through `NamedParameterJdbcTemplate` with named parameters (user rule; ArchUnit-enforced).
- **Tests.** 30 ITs (P-01…P-18) + 2 ArchUnit tests in tc-persistence, `MigrationsIT`/`RolesAndGrantsIT` in tc-schema-migrator; test model (`IngestBatchBuilder`, `OtlpJson`, `TestPartitions`) in the tc-persistence test-jar, `JdbcProbe` additions in tc-test-infra. ITs exercise the grant model via `SET ROLE` (`tc_ingester` for writes, `tc_query` for reads).
- **Coverage.** tc-persistence line 100 %, branch 96.9 %, enforced by `jacoco:check` (0.85/0.75) at verify.
- **Doc deviations (written into 04 with "Deviation (Phase 2)" notes).** §5.2: link JSON has no `flags`; an empty OTLP value is stored as JSON `null`. §8.4 (+§8.1): root tiebreak `(span_id < 0), span_id` — unsigned order matching `SpanId.compareTo`. §4.2: seconds-only interval contract of the partition functions.

**Review addendum (subagent review + acceptance, fixed before hand-over).**

1. **Signed/unsigned span-id order.** SQL `ORDER BY span_id` is signed, `SpanId.compareTo` unsigned — root selection and span ordering could diverge from `TraceSummary.of`. Fixed with `(span_id < 0), span_id` everywhere; new P-15 tiebreak test; 04 updated.
2. **Tests ran as superuser.** The grant model was never exercised end-to-end. ITs now run under `SET ROLE tc_ingester`/`tc_query` (`RoleSwitchingDataSource`).
3. **Unguarded advisory lock.** `tryLock()` outside a transaction silently locked nothing; now throws `IllegalStateException` (test added).
4. **P-14 pinned a hand-copied query.** Now EXPLAINs the repository's own SQL (named parameters expanded to `$n`) with real binds under `force_generic_plan`, asserting execution-time pruning and the uk-counterpart index.
5. **Convention fix.** `Optional<SearchCursor>` parameter replaced by overloads; field injection removed from tests; `jacoco:check` wired; `coveredUntil()` = min over per-parent max; duplicate criteria deduped; container-reuse re-entrancy of fixtures.
6. **Language/JDBC rules (user).** All comments/Javadoc in Russian; `NamedParameterJdbcTemplate` with named parameters only — both added to `agent/orchestration/CONVENTIONS.md` and CLAUDE.md, applied to the whole reactor.

**Deferred.** T12 ArchUnit rule "DDL only in changelogs and the partition functions" (substance holds; the only DDL in Java is a test fixture). SQLSTATE 57014 (statement timeout) is exercised in Phase 5 (`QueryTimeoutIT`), P0001 (non-positive width) has no caller.

### 10.5 Phase 3 (2026-12-02)

**As built.**

- **tc-ingester.** `OtlpRecordDecoder` (OTLP protobuf parsing, whole-record rejection with `RejectionReason`, µs truncation), `IngestBatchBuilder` (resource hash over raw bytes, searchable keys = headers ∪ configured, caps, in-batch dedup), `ResourceWriteCache` (record-time staleness, after-commit recording via transaction synchronization, retention-window eviction), `IngestService` (`@Transactional` batch flow: expired skip+count, future/poison → DLQ before any write, DLQ outage fails the batch), `PartitionMaintainer` (`runOnce()`: advisory-locked ensure → drop → cleanup+analyze, each in its own transaction). `IngestResult` carries `expired`/`deadLettered` counts for the Phase-4 metrics. Test model: golden records encoded by the starter's real `KafkaSpanExporter` (committed `golden/*.bin`, build-failing diff via `IdpGoldenRecordsTest`), `InvalidRecords` factory (incl. null value/header tombstones), `RecordingDeadLetterPublisher`.
- **tc-query-api.** `TraceAssemblerImpl`, `AttributeSearchImpl` (criteria parsing with clamping warnings, opaque base64url cursor, empty-page short-circuit for fully-expired ranges), `BusinessOperationServiceImpl` (domain `OperationLinker` over `TraceAttributeLinks`), `QueryTransactions` (read-only tx with transaction-scoped `statement_timeout` via `set_config`, SQLSTATE 57014 → `QueryTimeoutException`), validated `BusinessOperationProperties`/`QueryProperties`/`RetentionSettings`. ITs run under the production roles (`tc_query` reads, `tc_ingester` fixtures) via `TestRoles`/`RoleSwitchingDataSource` (moved to tc-test-infra).
- **Shared.** `OtlpJson` promoted to tc-persistence main (the storage JSON encoding, used by both the writer and the ingester).
- **Tests.** 25 ingester ITs + 2 golden tests (A-01…A-07), 36 query ITs (A-08…A-12 + coverage tests); 295 tests in the reactor, all green. Coverage gates (`jacoco:check` 0.85/0.75) added to both modules: ingester 98.1 %/85.1 %, query-api 97.9 %/85.1 %.
- **Doc deviations ("Deviation (Phase 3)").** 03 §3.10: `runOnce()` shape, `recordOnCommit`, scheduling/metrics deferred to Phase 4. 03 §4.4: `empty` attribute type; per-transaction statement timeout; query-side `tcs.retention.window`; nullable operation start/end; a fully-expired valid range returns an empty page with the clamp warning instead of a 400.

**Review addendum (subagent review + acceptance, fixed before hand-over).**

1. **Poison-record hole (critical).** A null record value or null header value escaped the rejection path as an NPE and would have wedged the consumer partition (deterministic failure on every retry, never reaching the DLQ). Both are now explicit rejections/skips, covered by `InvalidRecords` entries and A-01/A-04.
2. **Unbounded cache.** `ResourceWriteCache` never evicted; entries older than the retention window are now swept on commit (eviction test included after a report/verify discrepancy was caught at acceptance).
3. **Misleading error.** A valid range entirely before the retention window returned `INVALID_TIME_RANGE` describing input the client never sent; now an empty page with the clamp warning (deviation note in 03 §4.4).
4. **Smaller fixes.** `IngestResult` expired/deadLettered counts (Phase-4 metrics need them), `NO_TIMESTAMP` explicit branch, rejection mapped by violation code, `Indexing`/`Retention` validation, single hash computation per resource group, `GoldenFiles` regeneration guard against CWD-relative stray writes, A-04 asserts DLQ details.
5. **Conventions sweep (user rules).** `requireNonNull` on nullable `queryForObject` returns; text blocks instead of `+` concatenation; all `@DisplayName` in Russian (251 translated); `Columns` helper in the span writer for readability. Recorded in `agent/orchestration/CONVENTIONS.md`.

**Accepted rule-letter deviations.** `IdpGoldenRecordsTest` is a plain JUnit test in tc-ingester (in-memory byte comparison needs no context; T13's spirit). `BusinessOperationPropertiesIT`/`QueryPropertiesIT` use `ApplicationContextRunner` because a start-up failure cannot be observed from a running context.

**Deferred to Phase 4.** Kafka listener/container, real `DeadLetterPublisher`, `@Scheduled` maintainer + start-up ordering, metrics from `IngestResult`, moving `IngesterTestConfiguration` wiring into main config, T12 ArchUnit ingest/query separation rule (currently enforced by module boundaries).


### 10.6 Review of Phases 0–3 (2026-12-03)

**Scope.** User-requested review of the committed Phases 0–3, the orchestration artifacts and the knowledge base. Phase 4 was not started.

**Functional corrections.**

1. Positive database timeouts below PostgreSQL's 1 ms resolution are rejected at configuration binding instead of silently disabling the timeout.
2. Partition intervals retain microsecond precision through Java/JDBC, and partition names include six microsecond digits. Integration coverage includes 500 ms and 1500 µs widths, exact bounds, idempotent re-run and migrator startup.
3. Attribute-search pagination uses immutable `trace_id DESC` order and a trace-id-only cursor. A regression test inserts late spans into both an already returned and a not-yet-returned trace and proves that the returned trace is not duplicated. Design documents 03, 04, 06 and 07 record the contract change.
4. SpEL evaluation, value conversion/`toString()` and searchable-key registration are all inside the interceptor's protected path; a tracing failure cannot break the business method or prevent later attributes.
5. Nested kvlists use the unambiguous `{"$kvlist":{...}}` encoding; bytes keep `{"$bytes":...}`. Recursive decoding covers tag-like user keys in nested maps and arrays while retaining compatibility with untagged stored objects.
6. `maxSpansPerTrace` and `maxPageSize` reject `Integer.MAX_VALUE`, keeping `limit + 1` safe.

**Convention and infrastructure corrections.** `Optional` is a return type only (the nullable span parent has an `Optional parent()` accessor); tests and test infrastructure use constructor injection, Russian comments/Javadoc, text blocks and `NamedParameterJdbcTemplate` with named parameters. Nullable scalar results are not implicitly unboxed. Aggregated Kafka export warnings retain the stack trace, and configured searchable keys are defensively copied. The P-14 plan fixture keeps `PREPARE + force_generic_plan + EXPLAIN ANALYZE EXECUTE` on one connection because PostgreSQL rejects `EXPLAIN (ANALYZE, GENERIC_PLAN)`; its plan assertions were not weakened.

**Verification.** Orchestrator-run `mvn spotless:apply && mvn verify` in `tcs-v2`: **BUILD SUCCESS**, all 9 modules, 305 tests, zero failures/errors/skips, all JaCoCo gates green. Static scans found no raw JDBC, positional SQL, field injection, stale cursor model or lossy interval conversion outside the architecture-rule fixtures. The single-file knowledge base now has eight automatic visible-only looping JavaScript/SVG flows, reduced-motion and hidden/offscreen pausing, responsive navigation and explicit implemented/planned boundaries. Chromium checks passed at 1440 px and 390 px: autoplay and full loop, anchors, reduced motion, no console errors and no horizontal overflow.

**Knowledge base.** `docs/knowledge-base/index.html` and `.agents/skills/tcs-knowledge-base/SKILL.md` are delivered in a separate commit whose footer identifies the review commit it reflects.


### 10.7 Phase 4 (2026-12-03)

**As built.**

- **Messaging.** `IngesterKafkaConfiguration` uses Boot's container-factory configurer, batch listeners, `AckMode.BATCH`, production concurrency 8 and unlimited `DefaultErrorHandler` retries with exponential back-off. `OtlpRecordListener` commits database work before returning for offset acknowledgement; SQLSTATE 23514 triggers `PartitionMaintainer.ensureNow()` and retry. `KafkaDeadLetterPublisher` synchronously publishes original key/value plus reason, exception, source partition and source offset headers.
- **Lifecycle/scheduling.** `StartupPartitionMaintenance` runs in SmartLifecycle phase 0, before the later-phase listener containers; failure aborts startup. `PartitionMaintenanceScheduler` uses fixed and initial delays equal to the maintenance interval because lifecycle owns the immediate run. Production wiring moved from test configuration to `IngesterConfiguration`; production self-OTLP export is disabled.
- **Metrics.** `IngestMetrics` implements every ingest meter from 03 §3.11. Metrics have explicit **at-least-once processing semantics**: only successfully committed delivery attempts count, failed transactions count nothing, and an intentional replay counts another attempt although database writes remain idempotent. The listener records them after the transactional proxy commits. `PartitionMaintainer` exposes a live non-negative `tcs.partitions.ahead` gauge and exact per-table dropped counters; `countEndingBefore` runs in the same locked transaction as the drop, and counters increment after commit.
- **Test infrastructure.** `KafkaProbe` produces records with headers and reads/resets offsets; `KafkaTopicsFixture` creates standard topics. The ingester test datasource defaults worker threads without an override to `tc_ingester`, so asynchronous listener/scheduler paths exercise production grants; independent probes remain superuser.

**Tests and gates.** M-01…M-08 are 14 real integration tests covering rows-before-offsets, real DLQ and continuation, replay idempotence and metric semantics, PostgreSQL outage/recovery, missing-partition recovery, observer-proven startup ordering and failure-aborts-startup, actual scheduled create/drop with exact counters, and no self-tracing. Final 10/10 consecutive gate: every run had 14 M tests green. Orchestrator and acceptor full `mvn verify`: **BUILD SUCCESS**, all 9 modules, **327 tests**, zero failures/errors/skips, all JaCoCo gates green (tc-ingester 97.4 % line / 84.0 % branch).

**Review addendum.** Independent review initially required seven corrections: concurrency 8, explicit replay-metric semantics, non-negative gauge, retry/DLQ duration validation, startup proof independent of 23514 recovery, asynchronous production roles and exact per-table/rollback counter assertions. Re-review required moving two plain tests into full-context ITs and using the real Kafka lifecycle phase. All were fixed; final independent verdict **APPROVE**, acceptance verdict **ACCEPT**. Reports: `agent/orchestration/reports/4-review.md`, `4-rereview.md`, `4-final-review.md`, `4-acceptance.md`, `4-flake-gate.md`.

**Documentation.** 03 §3.4/§3.5/§3.10/§3.11 and 04 §6.5/§7.1/§7.5 reflect the actual wiring, post-commit metrics, lifecycle, count-before-drop mechanics and microsecond partition names. Knowledge base updated separately after acceptance.


### 10.8 Phase 5 (2026-12-03)

**As built.**

- **REST.** All seven `/api/v2` endpoints reuse the Phase-3 services/views: trace by id, span lookup (new `SpanMatches` application API), attribute search/keys, business-operation definitions, operation by value and operations of a trace. RFC 9457 errors use the stable `code` catalogue; invalid path ids are 400, absent resources 404 and real database timeouts 503. Search preserves every repeated `attr.*` value, ANDs distinct pairs, deduplicates exact repeats and emits RFC 7234 Warning headers.
- **Security.** Stateless JWT resource server with real issuer discovery/JWKS validation, `SCOPE_tcs.read` on `/api/**`, public health/OpenAPI, configurable GET-only CORS with exposed `Warning`, and IPv4/IPv6 CIDR-restricted Prometheus. Production self-documentation uses managed springdoc.
- **OpenAPI.** `tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml` is generated from the live port-free document. `OpenApiConfiguration` adds the `x-attr-criteria` dynamic-input extension, shared ProblemDetail schema and actual 400/404/503/Warning contracts. `OpenApiIT` checks byte-for-byte parity and semantic completeness.
- **Replica fallback.** Conditional `ReplicaFirstDataSource` validates the replica first, caches health through the Clock-driven TTL and falls back to the configured primary. Both Hikari pools bind their own settings and close with the context; without fallback configuration the existing single datasource remains unchanged.
- **Test model.** Real `TestJwtIssuer` tokens with/without scope, early `@DynamicPropertySource` for Boot's production issuer auto-config, HTTP-side `tc_query` role filter and reusable IdP data through the real writer.

**Tests and review.** R-01…R-09 comprise 76 query-api tests covering exact UC JSON, span 0/1/n, dotted/repeated criteria and trace-id-only pages, cache TTL, business operations, real security/CORS/CIDRs, every ProblemDetail code with a lock-driven real timeout, OpenAPI parity and dead-replica fallback. The orchestrator's full verify caught and fixed a stale newest-first R-03 assumption; independent review required semantic OpenAPI, repeated-value preservation, CORS Warning exposure and convention cleanup, all completed. Final review **APPROVE**, acceptance **ACCEPT**.

**Final verification.** Orchestrator and acceptor `mvn verify`: **BUILD SUCCESS**, all 9 modules, **364 tests**, zero failures/errors/skips; Spotless and every JaCoCo gate green (query-api 97.0 % line / 80.8 % branch). Design 03 §4.13 records the new security/fallback/OpenAPI surface. No Phase 6 UI implementation was started. Knowledge base updated separately after acceptance.


### 10.9 Phase 6 (2026-12-03)

**As built.** Standalone `tcs-v2/tc-ui` npm project (not a Maven module) with exact-pinned React 19/TypeScript 5/Vite, React Router, TanStack Query, oidc-client-ts PKCE and generated openapi-typescript/openapi-fetch client. Routes `/`, `/traces/:traceId?span=` and `/operations/:definition` implement id/attribute search, keyset Load more, virtualized parent-depth waterfall, accessible native span drawer, operation chips/timeline, runtime config and OIDC login/renew/logout/error recovery. Browser MSW reuses R-shaped handlers with opaque base64url cursors and exact ProblemDetail titles. Multi-stage Docker/nginx delivery provides SPA fallback and no-store runtime `/config.json` injection.

**OpenAPI integration correction.** UI generation exposed missing nullability in the API document. `OpenApiNullabilityConfiguration` now reflects actual `@Nullable` view components into OpenAPI 3.1 type/null unions for the eight nullable fields, preserving non-null root fallbacks and free-form `AttributeView.value`. Canonical YAML regenerated; `OpenApiIT` checks byte and semantic parity, and UI fixtures no longer need type-double-casts.

**Tests and review.** U-01…U-06: **37 Vitest/Testing Library tests + 6 real Chromium tests/journeys**, all independently rerun by orchestrator and acceptor. Independent UI review found six issues: retained-user silent-renew recovery, late virtualized deep links/keyboard navigation, placeholder contrast, Lighthouse readiness, MSW cursor/ProblemDetail fidelity and duplicate error IDs; re-review found and fixed the manual-scroll loss of a tab stop. Final verdict **APPROVE**, acceptance **ACCEPT**.

**Final gates.** Typecheck/generation/build green; Lighthouse with actual-audited-page content and final-URL assertions scores **100 on search, trace/open drawer and operation timeline**; all emitted runtime JS+CSS = **114,573 B gzip**, below 300 KB. Docker image clean-build and ephemeral nginx smoke verified root/deep routes/assets/runtime config and removed its resources. Full backend verify: **BUILD SUCCESS**, 9 modules, **365 tests**, all JaCoCo gates green (query-api 96.3 % line / 78.1 % branch). External IdP availability is not claimed by deterministic OIDC fixtures; the real Keycloak journey belongs to demo 7-0. Plan 7-0 is added for the user-requested three-service Compose demo/load/README and remains separate from accepted Phase 6.


### 10.10 Phase 7-0 — full Docker Compose demo (2026-12-04)

**As built.** The independent `opentelemetry-demo` now has exactly three executable services: `idp-service`, `account-service` and `audit-service`, each using the real starter and explicit W3C propagation. T1/T2 follow IdP → account → audit, T3 follows IdP → audit. Typed annotations correlate T1/T2 by `idp.auth_session_id` and T2/T3 by SHA-256 `oauth.authorization_code`; `otp.attempt` is stored but not indexed. Second-factor issuance is atomic per session, codes are bound to their issuing client, state is bounded and secrets never enter attributes/logs. Nested commit: `62332b809729d8731dd8bdc41658a2df7309fe07`.

**Runtime.** Root Compose contains PostgreSQL least-privilege bootstrap, Kafka topic/DLQ init, migrator, ingester, query-api, Keycloak realm/users, all three business services, UI, business-load generator and profile-gated live verifier. Only loopback UI/query/IdP/Keycloak ports are published. Health/dependency gates, bounded JVM/container resources, internal JWKS with public issuer/audience validation and no Docker socket are enforced. Root and nested READMEs document cold start, UI journey, API, load, development, diagnostics, security and cleanup.

**Load and live proof.** The stdlib generator executes complete workflows with 80/10/5/5 scenarios, bounded workers/retries and graceful/finite runs. Three final cold runs each completed **300/300 operations**, real Keycloak/Chromium journey with zero JS errors, real DLQ continuation, PostgreSQL pause/lag/recovery without duplicates, CORS/JWT checks and zero OOM/restarts. Every bootstrap job exited 0 and all runtime services stayed healthy.

**Review corrections.** L-05 exposed and fixed missing W3C propagation. Independent review found and fixed second-factor concurrency, code/client binding, incomplete generated-secret scans and missing source provenance; re-review additionally required including the stopped background generator's fingerprints. Final scans merged **769/771/769** fingerprints across background, finite and verifier flows and found zero raw secrets in logs or any textual database values. Root/nested source-tree hashes were identical within and across all three runs, and all 88 evidence files per run were independently verified.

**Final verification.** Demo **27/27**, generator **17/17**, Compose/verifier **14/14**, full TCS reactor **365 tests**, UI **37 Vitest +6 Chromium**, ready Lighthouse **100/100/100**, runtime JS+CSS **114,573 B gzip**. Independent final review **APPROVE**, acceptance **ACCEPT** (`agent/orchestration/reports/7-final-review.md`, `7-acceptance.md`, `7-live-complete.md`). Evidence: `/tmp/tcs-live-phase7-complete/run{1,2,3}/`. This is finite demo smoke, not the profile-M benchmark owned by item 7-5.
