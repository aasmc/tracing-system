# 01 — Technology Overview for TCS v2

**Related documents:** [02 High-level design](02-high-level-design.md) · [03 Low-level design](03-low-level-design.md) · [04 Storage](04-storage-design.md) · [v1 technology overview](../design-v1/01-technology-overview.md)

## Purpose

The v1 overview (Tempo 3.x, Jaeger v2, ClickHouse backends, Promscale, OTel Collector processors) is still accurate and is not repeated here. This document covers only what the v2 concept depends on:

1. the OTLP trace data model and its protobuf encoding (§1);
2. how the OpenTelemetry Java SDK, as managed by Spring Boot 4.1, builds an OTLP request (§2);
3. how OTLP travels over Kafka in the OpenTelemetry ecosystem (§3);
4. how to decode OTLP in a Java backend (§4);
5. the Spring mechanisms behind `@TraceAttributes` (§5);
6. which lessons from existing backends v2 keeps (§6).

Facts were checked on 2026-11-28 against the sources in §7. Statements that could not be verified are marked **(unverified)** and are covered by the Phase-0 spike in 09.

---

## 1. OTLP trace data model and encoding

### 1.1 Message structure

OTLP 1.11.1 defines the trace export request as:

```text
ExportTraceServiceRequest                     (opentelemetry.proto.collector.trace.v1)
└─ repeated ResourceSpans resource_spans = 1
   ├─ Resource resource                       attributes such as service.name, host.name
   ├─ repeated ScopeSpans scope_spans
   │  ├─ InstrumentationScope scope           name, version, attributes
   │  ├─ repeated Span spans
   │  │  ├─ bytes trace_id (16)  bytes span_id (8)  bytes parent_span_id (8 or empty)
   │  │  ├─ string trace_state   fixed32 flags
   │  │  ├─ string name          SpanKind kind
   │  │  ├─ fixed64 start_time_unix_nano  fixed64 end_time_unix_nano
   │  │  ├─ repeated KeyValue attributes   uint32 dropped_attributes_count
   │  │  ├─ repeated Event events          uint32 dropped_events_count
   │  │  ├─ repeated Link links            uint32 dropped_links_count
   │  │  └─ Status status (code, message)
   │  └─ string schema_url
   └─ string schema_url
```

`TracesData` (opentelemetry.proto.trace.v1), the message meant for files and queues, has the same single field `repeated ResourceSpans resource_spans = 1`. The two messages therefore have **identical bytes**, and a consumer may decode a record as either.

Attribute values are `AnyValue`: one of `string_value`, `bool_value`, `int_value` (int64), `double_value`, `array_value`, `kvlist_value`, `bytes_value`.

### 1.2 Encodings

- **OTLP/protobuf** (binary): ids are raw bytes, times are `fixed64`. This is what v2 puts on Kafka.
- **OTLP/JSON**: protobuf JSON mapping with two deliberate deviations: `traceId` and `spanId` are case-insensitive **hex** strings (not base64), and enum fields such as `kind` are integers. 64-bit integers (`startTimeUnixNano`, …) are decimal strings. Because of the hex deviation, protobuf's generic `JsonFormat` cannot read OTLP/JSON ids correctly; a decoder needs custom handling. This is one reason v2 does not use JSON on the wire (02 ADR-01).

### 1.3 Differences from the v1 `TraceMessage`

| Aspect | v1 `TraceMessage` JSON | OTLP/protobuf |
|---|---|---|
| Resource | Repeated in every span (≈ 700 B each) | Once per `ResourceSpans` |
| Ids | Hex strings | Raw bytes |
| Times | Decimal strings of epoch nanos | `fixed64` |
| Schema owner | This project (`schemaVersion`) | OpenTelemetry (stable, versioned protocol) |
| Readers | TCS only | Collector, Tempo, Jaeger, any OTLP tool |

---

## 2. The OpenTelemetry Java SDK export path in Spring Boot 4.1

### 2.1 Versions

Spring Boot 4.1.x manages `opentelemetry.version` = **1.62.0** (checked in `spring-boot-dependencies` 4.1.3). The latest upstream release is 1.68.0; the starter uses whatever Boot manages, so it never mixes SDK versions with the application.

`spring-boot-starter-opentelemetry` 4.1.2 depends on `io.opentelemetry:opentelemetry-exporter-otlp` (runtime scope), which brings `opentelemetry-exporter-otlp-common` and `opentelemetry-exporter-common`. The marshalling classes in §2.3 are therefore already on every application's runtime classpath; the starter only has to declare `opentelemetry-exporter-otlp-common` with compile scope.

### 2.2 Span pipeline

```text
Tracer → SdkSpan → SpanProcessor.onEnd → BatchSpanProcessor queue (max 2048)
      → every scheduleDelay (5 s) or 512 spans → SpanExporter.export(Collection<SpanData>)
```

- `BatchSpanProcessor` calls `export` from one worker thread and waits up to `exporterTimeout` for the returned `CompletableResultCode`.
- Spans dropped because the queue is full are lost at the source; they never reach the exporter.
- A batch mixes spans of many traces. One trace's spans may be spread over several batches, so a backend always sees traces in fragments.

### 2.3 Marshalling: `TraceRequestMarshaler`

The OTLP exporters build requests with marshalers in `io.opentelemetry.exporter.internal.otlp.traces` (artifact `opentelemetry-exporter-otlp-common`). Checked in the 1.62.0 jar:

```java
// io.opentelemetry.exporter.internal.otlp.traces.TraceRequestMarshaler
public static TraceRequestMarshaler create(Collection<SpanData> spans);

// inherited from io.opentelemetry.exporter.internal.marshal.Marshaler (artifact opentelemetry-exporter-common)
public final void writeBinaryTo(OutputStream out) throws IOException;   // protobuf
public final void writeJsonTo(OutputStream out) throws IOException;     // OTLP/JSON
public abstract int getBinarySerializedSize();
```

`create` groups the spans by `Resource` and then by `InstrumentationScopeInfo`, producing a complete `ExportTraceServiceRequest`. The same jar also contains `LowAllocationTraceRequestMarshaler` (reusable, used by the exporters' low-allocation mode) and the per-message marshalers (`ResourceSpansMarshaler`, `SpanMarshaler`, …).

The package is named `internal`: it is not covered by the SDK's API stability guarantees. The risks and mitigations are in 02 ADR-01 and 03 §2.4: the version is pinned by Boot and a contract test decodes the output on every build.

**Alternative considered:** map `SpanData` to the generated `opentelemetry-proto` classes by hand. That adds `protobuf-java` to every microservice's classpath (a frequent source of version conflicts) and roughly 200 lines of mapping that the SDK already maintains. Rejected for the starter; the backend uses `opentelemetry-proto` for decoding (§4).

### 2.4 Precedent: `opentelemetry-java-contrib` Kafka exporter

`io.opentelemetry.contrib:opentelemetry-kafka-exporter` contains a `KafkaSpanExporter` and a `SpanDataSerializer implements Serializer<Collection<SpanData>>`. The serializer builds an `ExportTraceServiceRequest` from `ResourceSpansMarshaler.create(spans)` and returns `toByteArray()`. So the OpenTelemetry project itself uses the internal marshalers to put OTLP/protobuf on Kafka. Its stability level could not be read from the README **(unverified)**.

The starter does not use this artifact because it does not group by trace id (no trace-id key) and offers no hook for the searchable-key headers; the starter's exporter is about 100 lines.

---

## 3. OTLP over Kafka in the OpenTelemetry Collector

Collector-contrib v0.166.0 (released 2026-11-24). Both components are **beta** for traces.

### 3.1 `kafkaexporter`

| Setting | Default | Meaning |
|---|---|---|
| `encoding` | `otlp_proto` | Also `otlp_json`; for traces also `jaeger_proto`, `jaeger_json`, `zipkin_proto`, `zipkin_json` |
| `traces.topic` | `otlp_spans` | Target topic |
| `partition_traces_by_id` | `false` | When true, the trace id is the record key. The README does not specify the key's byte format **(unverified)** |
| `record_headers` | `{}` | Static headers on every record |
| `include_metadata_keys` | `[]` | Request metadata copied into headers |
| `signal_header` | `false` | Adds an `otelcol.signal` header |

With the Collector's own trace propagators configured, the exporter also injects `traceparent` / `tracestate` headers.

### 3.2 `kafkareceiver`

| Setting | Default | Meaning |
|---|---|---|
| `traces.topics` | `[otlp_spans]` | List of topics |
| `encoding` | `otlp_proto` | "The payload is decoded as OTLP Protobuf"; also `otlp_json`, `zipkin_*`, deprecated `jaeger_*` |

Since `ExportTraceServiceRequest` and `TracesData` are byte-identical (§1.1), a v2 record is a valid `otlp_proto` payload whichever of the two the receiver decodes. To read the TCS topic a Collector needs only `traces: {topics: [otlp-traces]}`.

### 3.3 What the starter adopts

- Encoding `otlp_proto` (the ecosystem default).
- Key = trace id, like `partition_traces_by_id: true`. The starter fixes the key format as 32 lowercase hex characters (the SDK's `SpanData.getTraceId()` form).
- Extra information goes into **headers**, as the Collector does with `record_headers` and `signal_header`; the value stays pure OTLP.
- The topic name stays `otlp-traces` (configurable), not `otlp_spans`.

---

## 4. Decoding OTLP in the backend

- **Artifact:** `io.opentelemetry.proto:opentelemetry-proto` **1.11.1-alpha** (latest on Maven Central, 2026-09-29). It contains the classes generated from the OTLP `.proto` files and depends on `com.google.protobuf:protobuf-java`. The `-alpha` suffix refers to the Java artifact's packaging; the trace protocol itself is stable.
- **API:** `ExportTraceServiceRequest.parseFrom(byte[])` (or `TracesData.parseFrom`), then `getResourceSpansList()`, `getScopeSpansList()`, `getSpansList()`. Ids are `ByteString`: `trace_id` is 16 bytes, `span_id` 8 bytes, `parent_span_id` 0 or 8 bytes.
- **Validation** is the backend's job: protobuf accepts a trace id of any length. Records with an invalid id length, an all-zero id, or `end < start` are rejected as poison (03 §3.6).
- In tests, the same classes decode what the starter produced, which makes them the starter's contract test.

---

## 5. Spring mechanisms behind `@TraceAttributes`

| Mechanism | Use in the starter |
|---|---|
| `@java.lang.annotation.Repeatable(TraceAttributes.class)` on `@TraceAttribute` | Lets a method carry several `@TraceAttribute`. The compiler stores two or more of them inside the container `@TraceAttributes`, whose element **must** be named `value` for the container to be accepted by `@Repeatable`. |
| `DefaultPointcutAdvisor` with `AnnotationMatchingPointcut(null, TraceAttribute.class, true)` ∪ the same for `TraceAttributes` | A method with one annotation carries `@TraceAttribute`; a method with several carries only the container, so the pointcut must match both. `checkInherited = true` also matches annotations declared on interface or superclass methods. An AspectJ `@annotation(…)` pointcut does not: it sees only the implementation method's annotations (Phase 0 spike 0-15). |
| `AnnotatedElementUtils.findMergedRepeatableAnnotations(method, TraceAttribute.class)` | Returns the annotations from both forms in declaration order, including those on interface methods when looked up on the most specific method (`AopUtils.getMostSpecificMethod`). |
| `MethodBasedEvaluationContext` (spring-context) | SpEL context that resolves `#paramName` (needs `-parameters`, which Boot's parent enables), `#p0` and `#a0`, lazily. The same mechanism powers `@Cacheable` keys. |
| `CachedExpressionEvaluator` pattern | Expressions are parsed once per (method, expression) and cached. |

---

## 6. Lessons kept from existing backends

| Lesson | Source | v2 use |
|---|---|---|
| Kafka as the write-ahead log; ingesters commit after durable write | Tempo 3.x "Rhythm", Jaeger ingester | ADR-02 |
| Partial traces are normal; assemble at read time | Collector `groupbytrace`, Tempo | No trace header table; read-time summary (ADR-04) |
| Index only chosen attributes | Tempo dedicated columns, Jaeger tag indexes | Producer-declared searchable keys (ADR-05) |
| Retention by dropping whole time partitions | Tempo blocks, Promscale chunks, ClickHouse TTL by partition | ADR-03 |
| Separate the resource from spans | OTLP itself, ClickHouse exporter's resource columns | `resource` table keyed by hash |
| DLQ for poison input | Jaeger ingester, Spring Kafka | `otlp-traces.dlq` |
| A trace-by-id lookup touches only the trace's time range | Tempo (block time ranges), Jaeger Cassandra | Trivially satisfied: the whole window is ≤ 8 partitions |

What none of these tools offers, and what TCS v2 adds, is a **business operation view**: joining traces that share no trace id or span link but share business keys, with alias keys bridging steps (02 ADR-06).

---

## 7. References

- OTLP specification 1.11.1: https://opentelemetry.io/docs/specs/otlp/
- Collector-contrib `kafkaexporter`: https://github.com/open-telemetry/opentelemetry-collector-contrib/blob/main/exporter/kafkaexporter/README.md
- Collector-contrib `kafkareceiver`: https://github.com/open-telemetry/opentelemetry-collector-contrib/blob/main/receiver/kafkareceiver/README.md
- Collector-contrib releases (v0.166.0): https://github.com/open-telemetry/opentelemetry-collector-contrib/releases
- opentelemetry-java (latest 1.68.0), `exporters/otlp/common`: https://github.com/open-telemetry/opentelemetry-java/tree/main/exporters/otlp/common
- opentelemetry-java-contrib `kafka-exporter`, `SpanDataSerializer`: https://github.com/open-telemetry/opentelemetry-java-contrib/tree/main/kafka-exporter
- `opentelemetry-proto` on Maven Central: https://repo1.maven.org/maven2/io/opentelemetry/proto/opentelemetry-proto/maven-metadata.xml
- Local verification: `opentelemetry-exporter-otlp-common-1.62.0.jar` (class list, `javap` of `TraceRequestMarshaler` and `Marshaler`), `spring-boot-dependencies-4.1.3.pom`, `spring-boot-starter-opentelemetry-4.1.2.pom`
