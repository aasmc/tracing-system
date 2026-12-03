# 05 — TCS v2: Domain Model

**Related documents:** [02 High-level design](02-high-level-design.md) · [03 Low-level design](03-low-level-design.md) · [04 Storage](04-storage-design.md) · [08 ER diagrams](08-er-diagrams.md) · [v1 domain model](../design-v1/05-domain-model.md)

The v2 domain is much smaller than v1's: there is no enrichment, no configuration aggregate with revisions, no persisted business operation and no digest tier. What remains is (a) the trace data model taken from OTLP, (b) the rules that decide what is stored, searchable and kept, and (c) the business operation walk.

Everything in this document lives in `tc-domain` (`ru.aasmc.tracing.collector.domain`), is plain Java 25 with no framework dependency, and is tested with plain JUnit (09 Phase 1).

---

## 1. Ubiquitous language

| Term | Meaning |
|---|---|
| **Span** | One OTLP span: an operation with a trace id, span id, optional parent, times, kind, status, attributes, events and links. |
| **Trace** | All spans sharing one trace id within the retention window. Assembled at read time; never stored as a unit. |
| **Fragment / record** | One Kafka record from `otlp-traces`: an `ExportTraceServiceRequest` holding some spans of one trace. A trace usually arrives as several fragments. |
| **Received time** (`received_at`) | The Kafka record timestamp of the fragment that carried a span. Decides partition and expiry. |
| **Resource** | The OTLP resource of a fragment (service name, instance, host, …), stored once per distinct content. |
| **Retention window** | How long spans are kept, counted from received time (default 1 h). |
| **Partition width** | The time span of one storage partition (default 10 min). |
| **Searchable attribute** | A span attribute whose key is declared searchable for the record (by the producer's headers or TCS configuration). Its values are indexed. |
| **Indexed value** | The canonical text form of a searchable attribute value, one per scalar. |
| **Criterion** | `(key, value)` in a search; a search matches traces having all its criteria. |
| **Business operation definition** | A named, ordered list of correlation keys; the first is the **primary key**. Configuration, not data. |
| **Correlation key** | An attribute key that identifies one business operation across traces (e.g. `idp.auth_session_id`, `oauth.authorization_code`). |
| **Correlation** | One occurrence of a correlation key's value on a span: `(trace, span, key, value, start)`. |
| **Business operation** | The set of traces connected through shared correlation values of one definition. Computed on demand. |
| **Primary value** | A value of the definition's primary key inside a business operation; used as the operation's display id. |
| **Walk** | The breadth-first computation of a business operation from a starting trace or value. |
| **Truncated** | A result cut by a configured limit (spans per trace, traces per operation, walk rounds). |

---

## 2. Contexts

```mermaid
flowchart LR
    subgraph producer[Producer context — starter]
        TA[TraceAttribute / TraceAttributes]
        SK[SearchableAttributeKeys]
    end
    subgraph ingestion[Ingestion context — tc-ingester]
        OD[OTLP decoding]
        RW[RetentionWindow]
        SS[SearchableKeys selection]
        IV[IndexedValues]
    end
    subgraph query[Trace query context — tc-query-api]
        TS[TraceSummary]
        TQ[AttributeQuery]
    end
    subgraph linking[Business operation context — tc-query-api]
        BD[BusinessOperationDefinition]
        OL[OperationLinker]
        BO[BusinessOperation]
    end
    producer -- "published language: OTLP/protobuf + tcs-searchable-attribute headers" --> ingestion
    ingestion -- "shared kernel: TraceId, SpanId, AttributeValue, Span" --> query
    query -- "shared kernel" --> linking
```

- **Producer → Ingestion** is a published language: OTLP is owned by OpenTelemetry; the one TCS-specific element is the repeated `tcs-searchable-attribute` header.
- **Shared kernel** (`domain.trace`, `domain.attribute`): ids, attribute values, spans, used by every TCS module.
- The business operation context depends on the query context only through the `CorrelationLookup` port (§4.3).

Packages:

| Package | Content |
|---|---|
| `domain.trace` | `TraceId`, `SpanId`, `Span`, `SpanKind`, `StatusCode`, `SpanStatus`, `SpanEvent`, `SpanLink`, `DroppedCounts`, `EpochNanos`, `Resource`, `ResourceHash`, `InstrumentationScope`, `SpanWithService`, `TraceSummary` |
| `domain.attribute` | `AttributeValue`, `Attributes`, `SearchableKeys`, `IndexedValues` |
| `domain.retention` | `RetentionWindow` |
| `domain.operation` | `BusinessOperationDefinition`, `KeyValue`, `Correlation`, `BusinessOperation`, `OperationLinker`, `CorrelationLookup`, `WalkLimits`, `WalkStart` |
| `domain` | `DomainViolationException`, `ViolationCode` |

**Deviation (Phase 1).** Keys are plain `String`s (no `AttributeKey`), and span flags are the OTLP `int` (no `TraceFlags`); neither had a rule to enforce. `AttributeCriterion` is added with the search use case in Phase 3. A missing (`null`) argument is a programming error and throws `NullPointerException`; `DomainViolationException` with a `ViolationCode` (`INVALID_TRACE_ID`, `INVALID_SPAN_ID`, `INVALID_TIME`, `INVALID_SPAN`, `INVALID_TRACE_SUMMARY`, `INVALID_RETENTION_WINDOW`, `INVALID_OPERATION_DEFINITION`, `INVALID_WALK_LIMITS`, `KEY_NOT_IN_DEFINITION`) is reserved for broken rules.

---

## 3. Value objects

### 3.1 `TraceId` and `SpanId`

```java
public record TraceId(long high, long low) implements Comparable<TraceId> {   // unsigned order = PostgreSQL uuid order
    public TraceId {
        if (high == 0 && low == 0) throw violation(INVALID_TRACE_ID, "trace id must not be all zero");
    }
    public static TraceId fromBytes(byte[] bytes);   // exactly 16 bytes
    public static TraceId parse(String hex);         // exactly 32 hex characters, any case
    public static TraceId fromUuid(UUID uuid);
    public String toHex();                           // 32 lowercase characters
    public UUID toUuid();
}

public record SpanId(long value) implements Comparable<SpanId> {               // unsigned order
    public SpanId {
        if (value == 0) throw violation(INVALID_SPAN_ID, "span id must not be zero");
    }
    public static SpanId fromBytes(byte[] bytes);    // exactly 8 bytes
    public static Optional<SpanId> parentFromBytes(byte[] bytes);   // empty array or 8 zero bytes → empty
    public static SpanId parse(String hex);          // exactly 16 hex characters
    public String toHex();
}
```

Invariants are the OTLP rules (non-zero, fixed lengths). They are external formats and therefore fixed in code.

### 3.2 Time

- `EpochNanos(long value)`: non-negative nanoseconds since the epoch; `toInstant()`; `toMicrosInstant()` for storage.
- A span's duration is `end − start` nanoseconds; `end < start` is a violation (`INVALID_TIME`).

### 3.3 Attributes

```java
public sealed interface AttributeValue {
    record StringValue(String value) implements AttributeValue {}
    record BoolValue(boolean value) implements AttributeValue {}
    record IntValue(long value) implements AttributeValue {}
    record DoubleValue(double value) implements AttributeValue {}
    record ArrayValue(List<AttributeValue> values) implements AttributeValue {}
    record KeyValueListValue(Attributes values) implements AttributeValue {}
    record EmptyValue() implements AttributeValue {}             // an OTLP AnyValue with no field set
    record BytesValue(byte[] value) implements AttributeValue {}   // equals/hashCode by content, copied in and out
}

public record Attributes(SequencedMap<String, AttributeValue> values) {   // producer's order, unmodifiable
    public Optional<AttributeValue> get(String key);
}
```

Doubles are kept as sent, NaN and infinities included (OTLP allows them; the JSON mapping of the storage layer decides how to write them).

### 3.4 `SearchableKeys` and `IndexedValues`

```java
/** The attribute keys whose values are indexed for one record. */
public record SearchableKeys(Set<String> keys) {
    /** Keys declared by the record's producer plus keys configured in TCS. */
    public static SearchableKeys of(Collection<String> declaredByProducer, Collection<String> configured);
    public boolean contains(String key);
}

/** Canonical text forms of one attribute value, as stored in and searched against the attribute index. */
public final class IndexedValues {
    public static List<String> of(AttributeValue value, int maxLength);
}
```

Rules of `IndexedValues.of`:

| Value | Result |
|---|---|
| `StringValue` | `[value]` |
| `BoolValue` | `["true"]` / `["false"]` |
| `IntValue` | `[Long.toString(value)]` |
| `DoubleValue` | `[Double.toString(value)]` |
| `ArrayValue` | concatenation of the scalar elements' results; nested arrays and maps skipped |
| `KeyValueListValue`, `BytesValue`, `EmptyValue` | `[]` |
| any result longer than `maxLength` characters (Unicode code points) | dropped |

The ingester additionally caps the number of indexed values per span (`max-values-per-span`); the cap is applied by the caller so `IndexedValues` stays a pure function of one value.

### 3.5 `RetentionWindow`

```java
public record RetentionWindow(Duration window, Duration partitionWidth, Duration partitionsAhead,
                              Duration dropGrace, Duration futureTolerance) {

    /** Start of the partition that contains {@code now − window}: older records are not stored. */
    public Instant expiryBoundary(Instant now);

    public boolean isExpired(Instant receivedAt, Instant now) {
        return receivedAt.isBefore(expiryBoundary(now));
    }

    public boolean isTooFarInFuture(Instant receivedAt, Instant now) {
        return receivedAt.isAfter(now.plus(futureTolerance));
    }

    /** Partitions ending at or before this instant may be dropped; never after the expiry boundary. */
    public Instant dropBoundary(Instant now) {
        Instant windowAndGraceAgo = now.minus(window).minus(dropGrace);
        Instant expiryBoundary = expiryBoundary(now);
        return windowAndGraceAgo.isBefore(expiryBoundary) ? windowAndGraceAgo : expiryBoundary;
    }

    /** Partitions must exist up to this instant. */
    public Instant coverUntil(Instant now) {
        return now.plus(partitionsAhead);
    }
}
```

Partition bounds are multiples of `partitionWidth` counted from `GRID_ORIGIN = 2000-01-01T00:00:00Z`, the origin of `date_bin` in the partition functions (04 §7.1), so Java and SQL agree for any width.

Invariants (checked in the constructor, values come from configuration):

- all durations positive, `dropGrace` may be zero;
- `partitionWidth` a whole number of microseconds, the resolution of the database's timestamps;
- `futureTolerance < partitionsAhead`, so a record accepted as "not too far in the future" always has a partition;
- `window ≥ partitionWidth`.

**Key property (tested):** for every `now`, every partition that `dropBoundary(now)` allows to drop ends at or before `expiryBoundary(now)`. The cap at the expiry boundary gives this directly; it is needed because a partition created with an earlier width can end off the current width's grid, where `now − window − grace` alone could already pass it. Therefore the ingester never inserts into a partition the maintainer may drop.

### 3.6 `Resource`, `ResourceHash`, `InstrumentationScope`

```java
public record Resource(Attributes attributes, String schemaUrl) {
    public String serviceName();   // attribute service.name when it is a non-empty string, else "unknown_service"
}

public record ResourceHash(long value) {
    /** First 8 bytes of SHA-256 over len(encoded) as 4 bytes big-endian, the encoded resource and the UTF-8 schema URL. */
    public static ResourceHash of(byte[] encodedResource, String schemaUrl);
}

public record InstrumentationScope(String name, String version, Attributes attributes) {}
```

The hash is computed over the protobuf bytes in the ingester (where they exist); the domain function only takes bytes, so it has no protobuf dependency.

### 3.7 `Span`

```java
public record Span(
        TraceId traceId, SpanId spanId, @Nullable SpanId parentSpanId,
        String name, SpanKind kind, EpochNanos start, EpochNanos end,
        SpanStatus status, int flags, String traceState,
        Attributes attributes, List<SpanEvent> events, List<SpanLink> links,
        DroppedCounts dropped) {
    public Span {
        if (end.value() < start.value()) throw violation(INVALID_TIME, "span ends before it starts");
        if (spanId.equals(parentSpanId)) throw violation(INVALID_SPAN, "span is its own parent");
    }
    public long durationNanos();
    public boolean isRoot();       // no parent
    public boolean isError();      // status code ERROR
}
```

**Deviation (Phase 3 review).** `parentSpanId` is a `@Nullable SpanId` record component, not `Optional<SpanId>`: the conventions allow `Optional` only as a return type. `Span.parent()` returns `Optional<SpanId>` for callers that want it; `SpanId.parentFromBytes` is unchanged.

`SpanKind` (UNSPECIFIED, INTERNAL, SERVER, CLIENT, PRODUCER, CONSUMER) and `StatusCode` (UNSET, OK, ERROR) carry the OTLP numeric codes used in storage; `fromCode` maps a code this version does not know to UNSPECIFIED / UNSET, so a newer producer never sends a record to the DLQ for it. `DroppedCounts`, `SpanEvent.droppedAttributes` and `SpanLink.droppedAttributes` are `long`, because OTLP sends the counts as unsigned 32-bit numbers. `SpanStatus.message` and `traceState` are `""` when absent, as in protobuf.

---

## 4. Aggregates and services

### 4.1 `TraceSummary` (read model)

```java
public record TraceSummary(
        TraceId traceId, String rootServiceName, String rootSpanName, boolean rootSpanFound,
        Instant start, Instant end, int spanCount, int errorCount, SortedSet<String> serviceNames) {

    /** Summary of the spans of one trace; the spans may be any subset of the trace. */
    public static TraceSummary of(List<SpanWithService> spans);   // SpanWithService(String serviceName, Span span)
}
```

Rules:

1. The **root** is the earliest-starting span without a parent; ties broken by span id (unsigned).
2. If no span lacks a parent (the root fragment has not arrived or has expired), the earliest span stands in for it and `rootSpanFound = false`.
3. `start` = earliest start; `end` = latest end; `spanCount`, `errorCount` and `serviceNames` over all spans.
4. The summary is the same for any order of the input (tested with permutations).

The query API computes the same summary in SQL for search pages (04 §8.4); a test asserts both produce equal results for the same spans.

### 4.2 `BusinessOperationDefinition`

```java
public record BusinessOperationDefinition(String name, String description, List<String> keys) {
    public BusinessOperationDefinition {
        // name non-blank; keys non-empty, non-blank, unique
    }
    public String primaryKey() { return keys.getFirst(); }
    public boolean hasKey(String key);
}
```

There are no lifecycle states: a definition exists while it is in configuration. Changing it changes the result of the next walk.

### 4.3 `OperationLinker` and the `CorrelationLookup` port

```java
public record KeyValue(String key, String value) {}

public record Correlation(TraceId traceId, SpanId spanId, String key, String value, Instant spanStart) {}

public sealed interface WalkStart {
    record FromTrace(TraceId traceId) implements WalkStart {}
    record FromValue(KeyValue value) implements WalkStart {}
}

public record WalkLimits(int maxTraces, int maxRounds) {}          // positive, maxTraces < Integer.MAX_VALUE (one more is looked up); from configuration

public interface CorrelationLookup {
    Set<TraceId> tracesWith(Collection<KeyValue> values, int limit);
    List<Correlation> valuesOf(Collection<TraceId> traces, Collection<String> keys);
}

public final class OperationLinker {
    public OperationLinker(CorrelationLookup lookup, WalkLimits limits);
    public BusinessOperation link(BusinessOperationDefinition definition, WalkStart start);
}
```

```java
public record BusinessOperation(
        BusinessOperationDefinition definition,
        SortedSet<TraceId> traces,        // sorted by id
        List<Correlation> correlations,   // every correlation found on the traces, for the definition's keys;
                                          // sorted by trace, span start, span, key, value, so equal content is equal
        boolean truncated) {

    public SortedSet<String> primaryValues();          // values of definition.primaryKey()
    public List<Correlation> correlationsOf(TraceId traceId);
    public boolean isEmpty();                           // no correlations at all
}
```

**Walk rules** (algorithm in 03 §4.9.2):

1. A `FromValue` start must use one of the definition's keys (`KEY_NOT_IN_DEFINITION`).
2. Only the definition's keys are followed. Two definitions never mix, even if they share a key.
3. Each round adds the traces reachable through the newly found values, then the values found on the newly added traces.
4. The walk ends when a round finds nothing new, after `maxRounds` rounds, or when more than `maxTraces` traces would be known; in the last two cases `truncated = true`. At the trace limit the walk keeps the new traces with the smallest ids (and still loads their values), so a cut operation is deterministic.
5. The result is independent of the order in which traces arrived and of the order the lookup returns rows (tested by permuting a fake lookup).
6. A trace that carries no value of the definition gives an empty operation (`isEmpty()`), which the API reports as "not part of this operation".

**Why a port.** The algorithm is the interesting logic; with a port it is tested in plain JUnit with an in-memory lookup (all IdP orderings, hubs, cycles, limits), while the SQL behind the port is tested once in `tc-persistence` with Testcontainers.

### 4.4 Class diagram

```mermaid
classDiagram
    class TraceId { +long high; +long low; +fromBytes(byte[]); +parse(String); +toHex() }
    class SpanId { +long value; +fromBytes(byte[]); +parse(String); +toHex() }
    class Span {
        +TraceId traceId
        +SpanId spanId
        +SpanId parentSpanId  // @Nullable
        +String name
        +SpanKind kind
        +EpochNanos start
        +EpochNanos end
        +SpanStatus status
        +Attributes attributes
        +List~SpanEvent~ events
        +List~SpanLink~ links
        +durationNanos() long
        +isRoot() boolean
    }
    class Attributes { +Map~String, AttributeValue~ values }
    class AttributeValue { <<sealed>> }
    class Resource { +Attributes attributes; +String schemaUrl; +serviceName() }
    class ResourceHash { +long value }
    class InstrumentationScope { +String name; +String version }
    class SearchableKeys { +contains(String) boolean }
    class IndexedValues { +of(AttributeValue, int) List~String~ }
    class RetentionWindow { +isExpired(Instant, Instant); +dropBoundary(Instant); +coverUntil(Instant) }
    class TraceSummary { +of(List) TraceSummary }
    class BusinessOperationDefinition { +String name; +List~String~ keys; +primaryKey() }
    class OperationLinker { +link(definition, start) BusinessOperation }
    class CorrelationLookup { <<interface>> +tracesWith(values, limit); +valuesOf(traces, keys) }
    class BusinessOperation { +Set~TraceId~ traces; +List~Correlation~ correlations; +boolean truncated }
    class Correlation { +TraceId traceId; +SpanId spanId; +String key; +String value; +Instant spanStart }

    Span --> TraceId
    Span --> SpanId
    Span --> Attributes
    Attributes --> AttributeValue
    Resource --> Attributes
    IndexedValues ..> AttributeValue
    TraceSummary ..> Span
    OperationLinker --> CorrelationLookup
    OperationLinker ..> BusinessOperationDefinition
    OperationLinker ..> BusinessOperation
    BusinessOperation --> Correlation
    Correlation --> TraceId
```

---

## 5. Domain events

v2 has no persisted or published domain events. The facts the system reacts to are Kafka records (input) and the clock (partition maintenance). Observable outcomes are metrics (03 §3.11).

---

## 6. Mapping: OTLP → domain → tables

### 6.1 Record level

| Source | Domain | Table / column |
|---|---|---|
| Kafka record timestamp | `Instant receivedAt` | `span.received_at`, `trace_attribute.received_at`, `resource.last_seen_at` |
| Header `tcs-searchable-attribute` (repeated) | `SearchableKeys` (with configured keys) | decides `trace_attribute` rows |
| Record key | — (checked against the payload, metric only) | — |
| `ResourceSpans.resource` | `Resource`, `ResourceHash` | `resource.*`, `span.resource_hash`, `span.service_name` |
| `ScopeSpans.scope` | `InstrumentationScope` | `span.scope_name`, `scope_version`, `scope_attributes` |

### 6.2 Span level

| OTLP `Span` field | Domain | Column |
|---|---|---|
| `trace_id` | `TraceId` | `trace_id uuid` |
| `span_id` | `SpanId` | `span_id bigint` |
| `parent_span_id` | `@Nullable SpanId` | `parent_span_id bigint NULL` |
| `trace_state` | `String` | `trace_state` |
| `flags` | `int` | `flags` |
| `name` | `String` | `name` |
| `kind` | `SpanKind` | `kind smallint` |
| `start_time_unix_nano` | `EpochNanos` | `start_time timestamptz` (µs) |
| `end_time_unix_nano` | `EpochNanos` | `duration_ns = end − start` |
| `attributes` | `Attributes` | `attributes jsonb`; searchable ones also `trace_attribute` rows |
| `events` | `List<SpanEvent>` | `events jsonb` |
| `links` | `List<SpanLink>` | `links jsonb` |
| `dropped_*_count` | `DroppedCounts` | `dropped_counts jsonb` (only when non-zero) |
| `status` | `SpanStatus` | `status_code`, `status_message` |

### 6.3 Derived at read time

| Derived | From | Where |
|---|---|---|
| `TraceSummary` | spans of a trace | `TraceSummary.of`, SQL 04 §8.4 |
| `BusinessOperation` | `trace_attribute` rows of the definition's keys | `OperationLinker` + 04 §8.6 |

---

## 7. Cross-cutting rules

1. **Spans are immutable.** Nothing updates a span after insert; a replay inserts nothing.
2. **A record is all or nothing.** If one span is invalid, the whole record goes to the DLQ (03 §3.6).
3. **Searchability is decided per record** at ingest time. A key that becomes searchable later is searchable only for records ingested afterwards (no backfill in v2; with a one-hour window the gap closes by itself within an hour).
4. **Expiry is by received time**, not by span time. A trace whose fragments arrived 30 min apart loses its first fragment 30 min before its last one; the trace view then shows a partial trace (`rootSpanFound = false`).
5. **Business operations exist only while their traces exist.** When the T1 fragment expires, an operation started from T3 no longer reaches T1 unless another surviving trace carries T1's values.
6. **No PII rule in the domain.** Values are stored as sent; hashing secrets is the producer's responsibility (03 §2.6).
