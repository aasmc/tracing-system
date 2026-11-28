# Trace Collector System v2 (TCS v2) — Design Documentation

The second version of the design. The first version is kept in [../design-v1](../design-v1/README.md).

## The v2 brief

1. The starter sends **plain OTLP** instead of its own JSON `TraceMessage`.
2. The backend stays simple:
   1. it ingests the traces;
   2. it keeps them for **one hour**;
   3. it provides queries over them,
   4. by **trace id**, **span id**, or **custom attributes** added with `@TraceAttribute`;
   5. it still **joins traces of one business operation** (the Identity Provider login: first factor, second factor, token exchange);
   6. no enrichment;
   7. the annotation mechanism is extended with **`@TraceAttributes`**, so one method can add several attributes;
   8. the database is still **PostgreSQL**.

## Documents (suggested reading order)

| # | Document | Contents |
|---|---|---|
| 01 | [Technology overview](01-technology-overview.md) | OTLP data model and encodings, the OpenTelemetry Java SDK export path in Boot 4.1 (`TraceRequestMarshaler`), OTLP over Kafka in the Collector (`kafkaexporter`, `kafkareceiver`), decoding with `opentelemetry-proto`, Spring mechanisms behind `@TraceAttributes`, lessons kept from Tempo/Jaeger |
| 02 | [High-level design](02-high-level-design.md) | Scope, v1→v2 changes, requirements, load profiles, C4 context and containers, data flows, Kafka topics, deployment, ADR-01…ADR-11, capacity summary, reliability, security, alternatives |
| 03 | [Low-level design](03-low-level-design.md) | Starter v2 (exporter, encoder, searchable-key headers, `@TraceAttribute`/`@TraceAttributes`, interceptor), `tc-ingester`, `tc-query-api` (endpoints, DTOs, search, business operation walk), `tc-schema-migrator`, `tc-ui`, Maven layout |
| 04 | [Storage design](04-storage-design.md) | PostgreSQL 18 DDL as Liquibase changelogs, 10-minute partitions by Kafka record timestamp, partition functions, write and read SQL, capacity arithmetic, benchmark plan, configuration, roles, HA |
| 05 | [Domain model](05-domain-model.md) | Ubiquitous language, contexts, value objects (ids, attributes, `RetentionWindow`, `SearchableKeys`), `TraceSummary`, `OperationLinker` with its port, OTLP → domain → table mapping |
| 06 | [Use cases](06-use-cases.md) | UC-01…UC-12 with the IdP worked example, request/response samples, traceability |
| 07 | [Sequence diagrams](07-sequence-diagrams.md) | SD-00…SD-11 |
| 08 | [ER diagrams](08-er-diagrams.md) | Stored tables, logical model, configuration, partitioning and retention |
| 09 | [Implementation plan](09-implementation-plan.md) | TDD plan: reset of the v1 code base, starter v2, domain, data, application, messaging, REST, UI, E2E; test ids and use-case traceability |

## Design at a glance

- **Wire format.** Each Kafka record on `otlp-traces` is an OTLP/protobuf `ExportTraceServiceRequest` for the spans of **one trace** (key = trace id, 32 lowercase hex). It is produced by the SDK's own `TraceRequestMarshaler`, so it is byte-for-byte what the OTLP exporter would send, and an OTel Collector `kafkareceiver` can read the topic as is.
- **Searchable attributes without backend configuration.** The starter adds one `tcs-searchable-attribute` header per searchable key present in the record: keys set by `@TraceAttribute`, baggage tag fields and configured keys. The ingester indexes exactly those keys (plus optional configured keys for other producers).
- **`@TraceAttributes`.** `@TraceAttribute` is `@Repeatable`; the container's element is `value` (a Java requirement for repeatable containers), so `@TraceAttributes({…})` and repeated `@TraceAttribute` both work. SpEL sees the return value as root, plus `#result`, arguments by name (`#clientId`), `#p0`/`#a0` and `#args`. Values keep their type (string, boolean, long, double).
- **Write path.** `tc-ingester` batch listener → decode and validate → one PostgreSQL transaction per poll batch with `INSERT … SELECT FROM unnest(…) ON CONFLICT DO NOTHING` into `resource`, `span`, `trace_attribute` → offsets committed. Undecodable records go to `otlp-traces.dlq`.
- **Retention.** `span` and `trace_attribute` are partitioned by the **Kafka record timestamp** in 10-minute partitions; partitions are created, dropped and analyzed through `SECURITY DEFINER` functions, run every minute by one ingester at a time (advisory lock); partitions older than the 1-hour window are dropped. Both values are configuration.
- **Queries.** Trace by id, span by id, AND-search over searchable attributes with keyset paging, searchable keys for autocomplete. Summaries are computed at read time (no trace header table).
- **Business operations.** Definitions are configuration (`idp.login` = [`idp.auth_session_id`, `oauth.authorization_code`]). An operation is computed **at query time** as the connected component of traces sharing any of these values — a bounded breadth-first walk over `trace_attribute`. T1 →(`as-777`)→ T2 →(code)→ T3, regardless of arrival order.
- **Deployables.** `tc-ingester`, `tc-query-api`, `tc-schema-migrator` (job), `tc-ui` (React). Removed from v1: enricher, control plane, maintenance service, digest tier.

## Baseline capacity (profile M, sampling 1.0) — see 04 §9

- 1 000 traces/s, 20 000 spans/s average, 60 000 spans/s peak.
- On disk: ≈ 76 GB average, ≈ 226 GB in a peak hour (≈ 830 B per span incl. indexes, 70 min window).
- PostgreSQL: 16 vCPU, 64 GiB RAM, **1 TB NVMe** per node; primary + asynchronous replica.
- WAL ≈ 27 MB/s average, ≈ 80 MB/s peak; no WAL archiving (one-hour data is reloaded from Kafka instead of restored).
- Kafka `otlp-traces`: 24 partitions, 6 h retention, ≈ 190 GB across the cluster at RF 3 with zstd.

All figures are **assumptions** to be validated by the benchmark plan in 04 §10.

## Verified facts (2026-11-28)

Spring Boot 4.1 manages OpenTelemetry Java 1.62.0, whose `opentelemetry-exporter-otlp-common` contains `TraceRequestMarshaler.create(Collection<SpanData>)` and `Marshaler.writeBinaryTo(OutputStream)` (checked in the jar). Collector-contrib v0.166.0: `kafkaexporter`/`kafkareceiver` default encoding `otlp_proto`, default topic `otlp_spans`, `partition_traces_by_id` keys records by trace id. `opentelemetry-proto` latest is 1.11.1-alpha. Sources in 01 §7.
