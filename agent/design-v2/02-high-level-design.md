# 02 — Trace Collector System v2 (TCS v2): High-Level Design

**Related documents**

- [01-technology-overview.md](01-technology-overview.md): OTLP over Kafka, the OpenTelemetry Java SDK export path, the Collector's Kafka components, and the lessons kept from v1
- [02-high-level-design.md](02-high-level-design.md): this document
- [03-low-level-design.md](03-low-level-design.md): the starter v2 and every TCS service
- [04-storage-design.md](04-storage-design.md): PostgreSQL schema, partitioning, SQL, sizing
- [05-domain-model.md](05-domain-model.md): domain model
- [06-use-cases.md](06-use-cases.md): use cases UC-01 … UC-12
- [07-sequence-diagrams.md](07-sequence-diagrams.md): sequence diagrams
- [08-er-diagrams.md](08-er-diagrams.md): ER diagrams
- [09-implementation-plan.md](09-implementation-plan.md): TDD implementation plan
- [../design-v1/](../design-v1/README.md): the first version, kept for reference

Use cases are referenced by ID (UC-xx) as defined in 06-use-cases.md. ADR-xx in this document are the v2 decisions; v1 ADRs are cited as "v1 ADR-xx".

---

## 1. Purpose and scope

TCS v2 is a deliberately small backend for the traces that Spring Boot 4 microservices publish to Kafka through `otlp-kafka-export-tracing-starter`. Compared with v1 the concept changed in two ways:

1. **The wire format is plain OTLP.** The starter no longer builds its own `TraceMessage` JSON. Each Kafka record value is a standard OTLP/protobuf `ExportTraceServiceRequest`, byte-identical to what the OTLP/HTTP exporter would POST to a collector (ADR-01).
2. **The backend is short-lived and simple.** It keeps traces for one hour, has no enrichment, no control plane and no digest tier.

TCS v2 must:

1. **Ingest** every OTLP trace record from the Kafka topic `otlp-traces` at sampling probability 1.0 (UC-01, UC-02, UC-03).
2. **Store** the spans in PostgreSQL 18 for a retention window of one hour (configurable), then drop them (UC-04).
3. **Query** traces:
   - by trace id (UC-05);
   - by span id (UC-06);
   - by searchable attributes, i.e. the custom attributes that services add with `@TraceAttribute` / `@TraceAttributes` (UC-07, UC-08).
4. **Join traces of one business operation**, for example the IdP login: first factor (T1), second factor (T2) and code-to-token exchange (T3) (UC-09, UC-10).
5. **Present** the results in a small React UI (UC-11).

The **starter** changes too (UC-12):

- It exports plain OTLP/protobuf, one record per trace, key = trace id.
- `@TraceAttribute` becomes repeatable through the new container annotation `@TraceAttributes`, so one method can add several attributes.
- SpEL expressions can read method arguments as well as the return value.
- Each record lists its searchable attribute keys in Kafka headers, so TCS knows what to index without any backend configuration.

**In scope:** the starter v2, the deployables in §6, the PostgreSQL schema `tc`, the Kafka topic contract, deployment, capacity and operations.

**Out of scope (v2):**

- Enrichment from other Kafka topics (v1 FR-05…FR-07). Removed by request.
- Retention beyond one hour, digest tier, compaction (v1 ADR-13).
- Runtime configuration through an admin API. Everything is static Spring configuration.
- PII masking and fine-grained roles. Access is all-or-nothing (§11.4).
- Metrics and logs.
- Running Kafka. The platform team operates it.

### 1.1 What changed from v1

| Topic | v1 | v2 |
|---|---|---|
| Wire format | Starter-specific `TraceMessage` v1 JSON | Standard OTLP/protobuf `ExportTraceServiceRequest` |
| Retention | FULL tier 7 d + DIGEST tier 90 d | 1 h (configurable), one tier |
| Partitions | Hourly / daily | 10 min (configurable), by Kafka record timestamp |
| Enrichment | Runtime-defined sources, `tc-enricher` | None |
| Searchable keys | Admin-managed registry with backfill | Declared by the producer in record headers, plus optional static keys |
| Business operations | Admin-defined, asynchronous union-find resolver, persisted operations | Statically configured definitions, linked at query time by a bounded graph walk (ADR-06) |
| Deployables | 6 services + UI | `tc-ingester`, `tc-query-api`, `tc-schema-migrator` (job), `tc-ui` |
| `@TraceAttribute` | One attribute per method, root object = return value | Repeatable (`@TraceAttributes`), arguments available, typed values |

The v1 lessons that still hold are kept: Kafka is the write-ahead log, offsets are committed after the database commit, writes are idempotent, retention drops whole partitions, only declared keys are indexed, and TCS never traces itself into `otlp-traces`.

---

## 2. Requirements

### 2.1 Functional requirements

| ID | Requirement | Use cases |
|---|---|---|
| FR-01 | Ingest **all** records from `otlp-traces` (sampling 1.0). Each value is an OTLP/protobuf `ExportTraceServiceRequest`. | UC-01 |
| FR-02 | Accept a trace split into many records (per `BatchSpanProcessor` batch, per service) and show it as one trace. | UC-01, UC-05 |
| FR-03 | Make replayed or duplicated records harmless: no duplicate spans. | UC-02 |
| FR-04 | Move records that cannot be decoded to `otlp-traces.dlq` with the original bytes and a reason. Ingestion continues. | UC-03 |
| FR-05 | Keep spans for a retention window (default 1 h) counted from the record's Kafka timestamp, then drop them. Pre-create partitions ahead of time. | UC-04 |
| FR-06 | Get a whole trace by trace id: span tree, resources, scopes, attributes, events, links, status. | UC-05 |
| FR-07 | Find the trace(s) containing a span id and open them at that span. | UC-06 |
| FR-08 | Search traces by one or more searchable attributes (AND), optionally narrowed by a time range inside the retention window, with keyset pagination. | UC-07 |
| FR-09 | Searchable attribute keys are the keys the producer declares in the record headers (set through `@TraceAttribute`, baggage tag fields or starter configuration) plus keys configured in TCS. | UC-01, UC-08 |
| FR-10 | Join the traces of one business operation: given a definition (a list of correlation keys) and a starting trace or key value, return every trace connected through shared key values, ordered in time. | UC-09, UC-10 |
| FR-11 | List the autocomplete data the UI needs: searchable keys seen in the window, configured business operation definitions. | UC-08, UC-11 |
| FR-12 | Provide a React UI: search, trace view (waterfall), span details, business operation timeline. | UC-11 |
| FR-13 | Starter: export plain OTLP/protobuf, one record per trace, key = trace id, searchable keys in headers. | UC-12 |
| FR-14 | Starter: `@TraceAttributes` container for repeatable `@TraceAttribute`; SpEL over the return value and the arguments; typed attribute values. | UC-12 |

### 2.2 Non-functional requirements

| ID | Category | Requirement (baseline profile M unless stated) |
|---|---|---|
| NFR-01 | Throughput | Sustain 1 000 traces/s ≈ 20 000 spans/s on average and 60 000 spans/s at peak, sampling 1.0. |
| NFR-02 | Freshness | p95 time from Kafka append to queryable ≤ 10 s at steady state. |
| NFR-03 | Durability | No loss of a span appended to `otlp-traces` while it is younger than the retention window, except the documented failover window of the asynchronous replica (§11.1). |
| NFR-04 | Idempotency | Replaying any offset range leaves the same rows. |
| NFR-05 | Query latency | Trace by id (≤ 10 000 spans) p95 < 500 ms. Span by id p95 < 300 ms. Attribute search p95 < 1 s. Business operation (≤ 200 traces) p95 < 1 s. |
| NFR-06 | Retention | Default window 1 h, partition width 10 min, so data lives between 60 and 70 minutes. Both are configuration, not code. |
| NFR-07 | Availability | Query API 99.5 %. Ingestion resumes from committed offsets after any outage; data older than the window is skipped. |
| NFR-08 | Scalability | Ingest scales horizontally up to the partition count of `otlp-traces` (24). |
| NFR-09 | Operability | TCS creates no Kafka topics. Every component exports Prometheus metrics and health probes. |
| NFR-10 | Security | TLS on every hop. The query API is an OAuth2 resource server (JWT). The UI uses OIDC Authorization Code + PKCE. |
| NFR-11 | Technology | Java 25, Spring Boot 4.1.3, Spring Kafka 4.1.x, PostgreSQL 18.7, Liquibase, OpenTelemetry Java 1.62.0 (managed by Boot), `opentelemetry-proto` 1.11.1-alpha. No Kafka Streams. |

### 2.3 Assumptions

All numbers are **assumptions** that the benchmark plan (04 §10) must confirm.

- A1. Average trace = 20 spans across 3–4 services, so ≈ 3–4 Kafka records per trace (one per service per export batch).
- A2. OTLP/protobuf ≈ 450 B per span (ids are raw bytes, times are fixed64) plus ≈ 700 B of resource per record, sent once per record instead of once per span.
- A3. zstd compresses OTLP/protobuf about 4× (less than JSON, which v1 assumed at 8×).
- A4. 3–6 searchable attribute values per trace (`user_id`, `client_id`, `auth.factor`, `idp.auth_session_id`, …).
- A5. Peak factor 3 lasts ≤ 2 h per day.
- A6. The topic uses `message.timestamp.type=LogAppendTime` (recommended) or producer clocks are NTP-synchronised.
- A7. Kafka ≥ 4.0 (KRaft), `auto.create.topics.enable=false`.

### 2.4 Load profiles

| Profile | Traces/s (avg) | Spans/s avg / peak | Spans in one 70-min window (peak) | Comment |
|---|---|---|---|---|
| **S** | 100 | 2 000 / 6 000 | 25 M | Small installation |
| **M** (baseline) | 1 000 | 20 000 / 60 000 | 252 M | Design target |
| **L** | 5 000 | 100 000 / 300 000 | 1.26 B | Above one PostgreSQL primary's comfortable write rate; see §13 |

---

## 3. C4 Level 1 — System Context

```mermaid
C4Context
    title TCS v2 — System Context
    Person(analyst, "Support engineer / developer", "Looks up traces by id, span id, user_id, client_id; follows a login across traces")
    System_Boundary(prod, "Instrumented microservices") {
        System(svc, "Spring Boot 4 services", "Use otlp-kafka-export-tracing-starter v2 and @TraceAttribute(s)")
    }
    System(tcs, "Trace Collector System v2", "Ingests OTLP from Kafka, keeps 1 h in PostgreSQL, serves queries and UI")
    System_Ext(kafka, "Kafka cluster", "Topics otlp-traces, otlp-traces.dlq (pre-created)")
    System_Ext(idp, "Corporate OIDC provider", "Authenticates UI users, issues JWTs")
    System_Ext(prom, "Prometheus / Grafana", "Scrapes TCS metrics")
    System_Ext(otelcol, "Optional OTel Collector", "May consume the same topic and forward to Tempo/Jaeger")

    Rel(svc, kafka, "Produces OTLP/protobuf records", "Kafka, key = trace id")
    Rel(tcs, kafka, "Consumes otlp-traces; produces DLQ", "Kafka")
    Rel(analyst, tcs, "Uses UI", "HTTPS")
    Rel(tcs, idp, "Validates tokens", "OIDC")
    Rel(prom, tcs, "Scrapes", "HTTP /actuator/prometheus")
    Rel(otelcol, kafka, "Consumes otlp-traces (optional)", "Kafka, otlp_proto")
```

Equivalent flowchart:

```mermaid
flowchart LR
    analyst([Support engineer]) -->|HTTPS| tcs[TCS v2]
    svc[Spring Boot services<br/>starter v2] -->|OTLP/protobuf records<br/>key = trace id| kafka[(Kafka<br/>otlp-traces)]
    kafka --> tcs
    tcs -->|undecodable records| dlq[(otlp-traces.dlq)]
    tcs -->|JWT validation| oidc[OIDC provider]
    prom[Prometheus] -->|scrape| tcs
    kafka -. optional .-> otelcol[OTel Collector<br/>kafkareceiver] -.-> tempo[Tempo / Jaeger]
```

Because the topic now carries standard OTLP, the optional Collector path needs no custom code: a `kafkareceiver` with `traces.topics: [otlp-traces]` and `encoding: otlp_proto` reads it directly (01 §3). TCS does not depend on it.

---

## 4. C4 Level 2 — Containers

```mermaid
C4Container
    title TCS v2 — Containers
    System_Ext(kafka, "Kafka", "otlp-traces (24 partitions), otlp-traces.dlq")
    Person(analyst, "Support engineer")
    System_Boundary(tcs, "TCS v2") {
        Container(ui, "tc-ui", "React 19, TypeScript, Vite; static files behind nginx", "Search, trace view, business operation timeline")
        Container(query, "tc-query-api", "Java 25, Spring Boot 4.1, Spring MVC, JDBC", "REST API: trace by id, span by id, attribute search, business operations")
        Container(ingester, "tc-ingester", "Java 25, Spring Boot 4.1, Spring Kafka", "Decodes OTLP, writes spans and attribute index; maintains partitions")
        Container(migrator, "tc-schema-migrator", "Spring Boot + Liquibase, Kubernetes Job", "Applies the schema before rollout")
        ContainerDb(pg, "PostgreSQL 18", "Primary + async streaming replica", "Schema tc: span, trace_attribute, resource; partitioned by received_at")
    }
    Rel(analyst, ui, "HTTPS")
    Rel(ui, query, "JSON over HTTPS, Bearer JWT")
    Rel(ingester, kafka, "Consumes otlp-traces, produces DLQ")
    Rel(ingester, pg, "INSERT … ON CONFLICT DO NOTHING; partition functions")
    Rel(query, pg, "SELECT (replica by default)")
    Rel(migrator, pg, "DDL as owner role")
```

Equivalent flowchart:

```mermaid
flowchart TB
    subgraph TCS v2
        ui[tc-ui<br/>React SPA]
        query[tc-query-api<br/>Spring MVC]
        ingester[tc-ingester<br/>Spring Kafka batch listener<br/>+ partition maintainer]
        migrator[tc-schema-migrator<br/>Liquibase Job]
        pg[(PostgreSQL 18<br/>primary)]
        replica[(replica)]
    end
    kafka[(otlp-traces)] --> ingester
    ingester -->|poison| dlq[(otlp-traces.dlq)]
    ingester --> pg
    pg -->|streaming replication| replica
    query --> replica
    ui --> query
    migrator --> pg
```

### 4.1 Container responsibilities

| Container | Responsibilities | Scaling |
|---|---|---|
| `tc-ingester` | Batch-consume `otlp-traces`; decode `ExportTraceServiceRequest`; extract searchable attributes using the record headers and configured keys; write one transaction per poll batch; commit offsets after the commit; send undecodable records to the DLQ; create future partitions and drop expired ones (one instance at a time, advisory lock). | Horizontal, ≤ 24 pods (partition count) |
| `tc-query-api` | REST API for the UI; trace assembly; attribute search with keyset pagination; business operation walk over `trace_attribute`; OpenAPI document. | Horizontal, stateless |
| `tc-schema-migrator` | Run Liquibase as the owner role; create roles' grants; create the first partitions. Runs as a Kubernetes Job before a rollout. | One run per release |
| `tc-ui` | Static SPA: search form, results table, trace waterfall, span details, business operation timeline. | Horizontal (nginx) |
| PostgreSQL 18 | Primary for writes, one asynchronous streaming replica for reads and failover. | Vertical |

The v1 services `tc-enricher`, `tc-control-plane` and `tc-maintenance` are gone. The only maintenance v2 needs (partition create and drop) is small enough to live in `tc-ingester` (ADR-07).

---

## 5. Data flow overview

### 5.1 Write path

```mermaid
flowchart LR
    m[Service method<br/>@TraceAttributes] -->|Span.current().setAttribute| sdk[OTel SDK span]
    sdk --> bsp[BatchSpanProcessor]
    bsp --> exp[KafkaSpanExporter v2<br/>group by trace id<br/>TraceRequestMarshaler]
    exp -->|value = ExportTraceServiceRequest bytes<br/>key = trace id hex<br/>headers tcs-searchable-attribute*| topic[(otlp-traces)]
    topic --> listener[tc-ingester<br/>batch listener]
    listener -->|decode error| dlq[(otlp-traces.dlq)]
    listener --> tx[one PG transaction<br/>resource + span + trace_attribute]
    tx --> commit[commit offsets]
```

1. A service method annotated with `@TraceAttribute` or `@TraceAttributes` returns. The starter's interceptor evaluates each SpEL expression and sets typed attributes on `Span.current()`. It also records each key in the starter's searchable key registry.
2. `BatchSpanProcessor` hands a batch to `KafkaSpanExporter`. The exporter groups the spans by trace id and serialises each group with `TraceRequestMarshaler` into an `ExportTraceServiceRequest`.
3. Each record carries key = trace id (32 lowercase hex characters) and one `tcs-searchable-attribute` header per searchable key present in the group.
4. `tc-ingester` polls a batch. It decodes each value with the `opentelemetry-proto` classes. It builds rows for `resource`, `span` and `trace_attribute`; the partition time is the Kafka record timestamp (`received_at`).
5. One transaction inserts all rows with `ON CONFLICT DO NOTHING`. After the commit the container commits the offsets (ADR-02).

### 5.2 Read path

```mermaid
flowchart LR
    ui[tc-ui] -->|GET /api/v2/traces/{traceId}| q[tc-query-api]
    ui -->|GET /api/v2/spans/{spanId}| q
    ui -->|GET /api/v2/traces?attr.user_id=u-42| q
    ui -->|GET /api/v2/business-operations/idp.login?key=…&value=…| q
    q --> r[(replica)]
```

- **Trace by id:** one indexed query over the `span` partitions in the window, joined with `resource`.
- **Span by id:** index lookup on `span(span_id)`, then trace by id for each hit.
- **Attribute search:** intersect `trace_attribute` index lookups per `(key, value)`, then summarise the page of trace ids from `span`.
- **Business operation:** a breadth-first walk alternating "traces having these (key, value) pairs" and "the definition's key values on these traces", bounded by configurable limits (ADR-06).

---

## 6. Deployables

| Deployable | Artifact | Kind |
|---|---|---|
| Starter v2 | `ru.aasmc:otlp-kafka-export-tracing-starter:0.1.0` (version bump for the wire change) | Library |
| `tc-ingester` | Spring Boot jar / OCI image | Deployment |
| `tc-query-api` | Spring Boot jar / OCI image | Deployment |
| `tc-schema-migrator` | Spring Boot jar / OCI image | Job (pre-upgrade hook) |
| `tc-ui` | nginx image with the SPA | Deployment |

---

## 7. Kafka topics

All topics are created by administrators. TCS never creates topics (`auto.create.topics.enable=false` on brokers, no `NewTopic` beans).

| Topic | Producer | Consumer | Partitions | Retention | Key | Value |
|---|---|---|---|---|---|---|
| `otlp-traces` | Starter v2 | `tc-ingester` (group `tc-ingester`), optional OTel Collector | 24 | 6 h (≥ TCS window + outage allowance) | trace id, 32 lowercase hex | OTLP/protobuf `ExportTraceServiceRequest` |
| `otlp-traces.dlq` | `tc-ingester` | Operators | 3 | 7 d | original key | original bytes; headers `tcs-dlq-reason`, `tcs-dlq-exception`, `tcs-dlq-source-partition`, `tcs-dlq-source-offset` |

Recommended topic settings for `otlp-traces`: `compression.type=zstd` (or producer-side zstd), `message.timestamp.type=LogAppendTime`, `max.message.bytes` ≥ the starter's largest batch (default 1 MiB is enough for 512 spans).

Kafka retention is longer than the TCS window so that an ingester outage of a few hours can be replayed; anything older than the window when it is finally consumed is counted and skipped (UC-04).

---

## 8. Deployment view (Kubernetes)

```mermaid
flowchart TB
    subgraph k8s[Kubernetes namespace tcs]
        ing[tc-ingester ×3<br/>2 vCPU / 2 GiB]
        qa[tc-query-api ×2<br/>1 vCPU / 1 GiB]
        ui[tc-ui ×2<br/>nginx 0.2 vCPU]
        job[tc-schema-migrator Job]
        ingress[Ingress TLS]
    end
    subgraph db[PostgreSQL 18 — Patroni]
        p[(primary<br/>16 vCPU / 64 GiB / 1 TB NVMe)]
        s[(async replica<br/>same size)]
    end
    ingress --> ui
    ingress --> qa
    ing --> p
    qa --> s
    job --> p
    p --> s
```

### 8.1 Workloads (profile M)

| Workload | Replicas | CPU request / limit | Memory | Notes |
|---|---|---|---|---|
| `tc-ingester` | 3 (up to 24) | 1 / 2 vCPU | 2 GiB | `concurrency` = 8 per pod → 24 consumers |
| `tc-query-api` | 2 | 0.5 / 1 vCPU | 1 GiB | Hikari pool 10 per pod |
| `tc-ui` | 2 | 0.1 / 0.2 vCPU | 128 MiB | Static |
| PostgreSQL primary | 1 | 16 vCPU | 64 GiB | 1 TB NVMe (04 §9) |
| PostgreSQL replica | 1 | 16 vCPU | 64 GiB | Same as primary; failover target |

### 8.2 Network and security boundaries

- The ingester talks to Kafka (SASL_SSL) and to the PostgreSQL primary only.
- The query API talks to the replica (and the primary as a fallback) and to the OIDC provider's JWKS endpoint.
- Only the Ingress is reachable from outside the namespace.
- Database credentials come from Kubernetes Secrets (or Vault through the platform's injector). There are three login roles, one per deployable (04 §12).

---

## 9. Architecture Decision Records

### ADR-01 — Plain OTLP/protobuf on Kafka, one record per trace

**Context.** v1 used a starter-specific JSON `TraceMessage`. Nothing else in the OpenTelemetry ecosystem reads it, the resource is repeated in every span, and every field had to be designed and versioned by us.

**Decision.** The record value is the protobuf encoding of `opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest`, produced by the SDK's `TraceRequestMarshaler` (01 §2.3). The exporter groups each `BatchSpanProcessor` batch by trace id and sends one record per trace with key = the trace id as 32 lowercase hex characters.

**Consequences.**
- The topic is readable by any OTLP-capable consumer, including the OTel Collector `kafkareceiver` (default encoding `otlp_proto`). The encoding of `ExportTraceServiceRequest` is byte-identical to `TracesData`, since both are `repeated ResourceSpans resource_spans = 1`.
- The resource and scope are sent once per record, not once per span, which cuts the wire size roughly in half compared with v1's JSON (A2).
- Keying by trace id keeps all fragments of a trace in one partition, as the Collector's `partition_traces_by_id` does.
- `TraceRequestMarshaler` is in an `internal` package of `opentelemetry-exporter-otlp-common`. Its version is pinned by Spring Boot's dependency management (1.62.0 for Boot 4.1), and a starter contract test decodes the bytes with `opentelemetry-proto` on every build, so an upgrade that breaks it fails the build, not production.
- OTLP/JSON is not used. Its hex-encoded ids differ from protobuf's canonical JSON mapping, so it would need a hand-written decoder in the ingester, and protobuf is smaller. It can be added later behind a `content-type` header if a debugging need appears.

### ADR-02 — Kafka is the write-ahead log; at-least-once delivery plus idempotent writes

Kept from v1 ADR-02. The ingester commits offsets only after the PostgreSQL transaction commits (`AckMode.BATCH` with a transactional batch listener). Every insert is `ON CONFLICT DO NOTHING` on a unique key that includes the partition column `received_at`, which is the Kafka record timestamp and is therefore the same on replay. A replay rewrites nothing.

### ADR-03 — Short retention by partition drop; partitions by record timestamp

**Decision.** `span`, `trace_attribute` and `resource` are range-partitioned on `received_at` (the Kafka record timestamp) with a configurable width (default 10 min). Partitions whose upper bound is older than `now() − retention` (default 1 h) are detached and dropped.

**Why the record timestamp and not span start time or `now()`?**
- `now()` would differ on replay, which breaks idempotency (ADR-02).
- Span start time comes from many producer clocks and from long-running spans; a late or skewed span would land in an already dropped or not yet created partition.
- The record timestamp is fixed per record and, with `LogAppendTime`, comes from the broker clock.

**Consequences.** Data lives between 60 and 70 minutes with the defaults. Spans of one trace exported minutes apart may sit in neighbouring partitions; trace lookups read all partitions of the window (at most 8), which is cheap with a per-partition index.

### ADR-04 — No trace header table; summaries are computed at read time

v1 kept a `trace_summary` row per trace, merged on every fragment. With one hour of data and at most a page of traces per request, v2 computes the summary (root span, services, span count, error count, duration) from `span` when it is read. This removes the hottest update path of v1 and the merge logic.

### ADR-05 — The producer declares searchable keys; only those are indexed

**Context.** Indexing every span attribute would multiply the write volume (≈ 10 attributes per span, 200 000 index rows/s at profile M). v1 kept an admin-managed registry; v2 has no admin API.

**Decision.** The starter adds one Kafka header `tcs-searchable-attribute` per searchable key present in the record. A key is searchable when it was set through `@TraceAttribute`, when it is a baggage tag field (`management.tracing.baggage.tag-fields`), or when it is listed in `management.otlp.tracing.searchable-attribute-keys`. The ingester indexes span attributes whose key is in the header set or in its own `tcs.indexing.additional-keys` (for producers that do not use the starter). Business operation keys must be searchable.

**Consequences.**
- No backend configuration is needed for new `@TraceAttribute` keys.
- Headers are metadata next to a standard OTLP value; any other consumer simply ignores them.
- Keys that are not searchable are still stored in `span.attributes` and are visible in the trace view, but cannot be searched.

### ADR-06 — Business operations are linked at query time

**Context.** v1 persisted business operations with an asynchronous union-find resolver, merge windows and hub guards. With a one-hour window and an attribute index already in place, the persistent machinery is not needed.

**Decision.** A business operation definition is static configuration: a name and an ordered list of correlation keys, the first of which is the primary key (for example `idp.login` = [`idp.auth_session_id`, `oauth.authorization_code`]). The query API computes an operation on demand as the connected component of traces that share any value of these keys, using a breadth-first walk over `trace_attribute` with configurable limits on rounds and traces.

**Consequences.**
- Nothing to keep consistent, merge or garbage-collect; replay and ordering of arrival do not matter (T3 before T2 is handled naturally).
- The cost is paid per request and is bounded by the limits; a truncated result says so.
- A definition change takes effect on the next request, including for data already stored.

### ADR-07 — Partition maintenance runs inside the ingester

Partition creation and dropping are two short SQL functions owned by the schema owner (`SECURITY DEFINER`). Every ingester instance schedules them every minute; `pg_try_advisory_xact_lock` makes sure only one runs at a time. A separate maintenance service would add a deployable for two statements.

### ADR-08 — Plain Spring Kafka consumers and producers; no Kafka Streams; no topic creation

Kept from v1 ADR-01.

### ADR-09 — Read from the replica; asynchronous replication

The query API reads from the streaming replica (fallback to the primary). Replication is asynchronous: synchronous replication would double commit latency for data that lives an hour. On failover the last few seconds of acknowledged spans may be lost (§11.1). If that is unacceptable, switch to `synchronous_commit = remote_write` — a configuration change, not a design change.

### ADR-10 — No self-tracing into `otlp-traces`

Kept from v1 ADR-12. TCS services do not use the starter and set `management.tracing.export.otlp.enabled=false`; otherwise every ingested batch would produce spans that are ingested again.

### ADR-11 — Compact natural ids

`trace_id` is stored as `uuid` (the 16 OTLP bytes) and `span_id` as `bigint` (the 8 bytes). These are external formats, not generated ids. Resource rows are keyed by a 64-bit hash of the encoded resource (8 bytes instead of a ≈ 700 B repeat per span). No surrogate ids are generated in v2.

---

## 10. Capacity summary

Details and arithmetic in 04 §9. All figures are assumptions for the benchmark plan.

| Item | Profile M (avg) | Profile M (peak hour) |
|---|---|---|
| Spans in the window (70 min) | 84 M | 252 M |
| `span` incl. indexes (≈ 830 B/span) | 70 GB | 209 GB |
| `trace_attribute` incl. indexes (≈ 265 B/row, 5 rows/trace) | 6 GB | 17 GB |
| Total PostgreSQL data | ≈ 76 GB | ≈ 226 GB |
| Recommended NVMe per node | 1 TB (data, WAL burst, `pg_wal` growth, room for profile changes) | |
| WAL | ≈ 27 MB/s | ≈ 80 MB/s |
| Kafka `otlp-traces` (6 h, RF 3, zstd) | ≈ 0.25 TB across the cluster | |
| PostgreSQL CPU / RAM | 16 vCPU / 64 GiB per node | |

The one-hour window removes the multi-terabyte storage of v1: the working set fits in a node with 1 TB of NVMe at profile M, and profile L (≈ 1 TB of data at peak) still fits on a larger node if the write rate is confirmed by the benchmark.

---

## 11. Reliability, scalability and operations

### 11.1 Delivery semantics

- **Producer → Kafka:** idempotent producer, `acks=all`, retries until `delivery.timeout.ms` (starter defaults). Spans dropped because the `BatchSpanProcessor` queue is full are lost at the source; the SDK counts them as dropped spans, and the queue size is a starter property.
- **Kafka → PostgreSQL:** at-least-once with idempotent inserts, i.e. effectively once (ADR-02).
- **Failover:** with asynchronous replication, transactions committed on the old primary but not yet replayed on the replica are lost, and their offsets are already committed. The window is the replication lag (normally < 1 s). Accepted for one-hour diagnostic data (ADR-09).

### 11.2 Failure modes

| Failure | Behaviour |
|---|---|
| Undecodable record | Sent to `otlp-traces.dlq` with the reason; the batch continues (UC-03). |
| PostgreSQL unavailable | The batch is retried with exponential back-off (capped at 30 s) forever; consumption pauses, nothing is committed, Kafka buffers (UC-04 note). |
| No partition for a row | The ingester creates the missing partitions synchronously and retries the batch once. |
| Record older than the window | Counted (`tcs.ingest.expired.records`) and skipped. |
| Ingester pod crash | Uncommitted batch is redelivered to another consumer; duplicates are ignored. |
| Replica down | The query API falls back to the primary. |
| Query too expensive | Statement timeout (configurable, default 5 s) → `503 QUERY_TIMEOUT`. |

### 11.3 Scalability

- Ingest: add pods up to 24 consumers. The write rate of one primary is the limit (benchmark 04 §10); profile L needs either a bigger primary or one of the alternatives in §13.
- Query: stateless, scale out; the replica can be duplicated.

### 11.4 Security overview

- The UI authenticates users with OIDC (Authorization Code + PKCE) and calls the API with a Bearer JWT.
- The query API is an OAuth2 resource server. It requires the scope `tcs.read` on every endpoint. There is no PII masking in v2; attribute values such as `user_id` are visible to every authorised user. If masking becomes necessary, it belongs in the query API's response mapping.
- Producers should not put secrets in attributes. The IdP example uses `oauth.authorization_code` as a correlation key; the code is single-use and short-lived, but the recommended practice is to hash it in the SpEL expression (03 §2.6).
- Database roles follow least privilege (04 §12).

### 11.5 Self-observability

| Metric | Source | Alert |
|---|---|---|
| `kafka_consumer_fetch_manager_records_lag_max` (group `tc-ingester`) | Micrometer Kafka binder | lag > 60 s of traffic for 5 min |
| `tcs.ingest.records`, `tcs.ingest.spans`, `tcs.ingest.attributes` | ingester | rate drops to 0 for 5 min |
| `tcs.ingest.dlq.records` | ingester | > 0 |
| `tcs.ingest.expired.records` | ingester | > 0 sustained |
| `tcs.ingest.batch.duration` | ingester | p95 > 2 s |
| `tcs.partitions.ahead` | ingester | < 2 |
| `tcs.query.duration` (per endpoint), `tcs.query.truncated` | query API | p95 above NFR-05 |
| PostgreSQL: replication lag, disk usage, checkpoints, WAL rate | postgres_exporter | lag > 10 s; disk > 70 % |

---

## 12. Compatibility and migration

- **Wire break.** v2 records are not `TraceMessage` JSON. The v1 backend (never deployed) and any v1 consumer cannot read them. The starter version goes to `0.1.0` and its README states the change.
- **Annotation compatibility.** Existing `@TraceAttribute(key, value)` usages keep working: the root object of the SpEL expression is still the return value. The only visible difference is that numeric and boolean results are now stored with their type instead of as strings (03 §2.6).
- **Topic.** The topic name stays `otlp-traces`. For a clean cut-over, drain it (or use a new consumer group starting at `latest`) when switching producers to v2.

---

## 13. Alternatives (only as alternatives)

| Alternative | When it is better | Cost |
|---|---|---|
| **OTel Collector + Grafana Tempo** reading `otlp-traces` with `kafkareceiver` | You want TraceQL, Grafana dashboards and long retention; the business operation join is done in Grafana by searching each key | Tempo object storage and operations; no business-operation view without custom code |
| **ClickHouse** (`clickhouseexporter` schema) | Profile L and above; full-attribute search without declaring keys | Another database to operate; no transactional semantics |
| **UNLOGGED PostgreSQL tables** | Maximum write rate on one node; data is only an hour old anyway | Tables are truncated after a crash and not replicated; recovery would require replaying Kafka from an older offset, which the at-least-once design does not track |
| **TimescaleDB hypertables** | Automatic chunk management and retention policies | Extension dependency; the partition logic here is a few short SQL functions |

v1's analysis of these options (v1 04 §14) remains valid for longer retention.
