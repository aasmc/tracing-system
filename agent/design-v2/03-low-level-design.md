# 03 — TCS v2: Low-Level Design

**Related documents:** [02 High-level design](02-high-level-design.md) · [04 Storage](04-storage-design.md) · [05 Domain model](05-domain-model.md) · [06 Use cases](06-use-cases.md) · [07 Sequence diagrams](07-sequence-diagrams.md)

Contents:

1. Conventions
2. `otlp-kafka-export-tracing-starter` v2
3. `tc-ingester`
4. `tc-query-api`
5. `tc-schema-migrator`
6. `tc-ui`
7. Cross-cutting: Maven layout, testing, build

---

## 1. Conventions

- Java 25, Spring Boot 4.1.3 for TCS (the starter stays on the Boot version its users run, currently 4.1.2), Jackson 3 (`tools.jackson.*`).
- TCS packages are under `ru.aasmc.tracing.collector.<module>`; the starter stays in `ru.aasmc.tracing.starter`.
- JDBC through `JdbcClient` / `NamedParameterJdbcTemplate`; no JPA. Every SQL statement is in 04.
- Every size, count and time limit is a configuration property with a default (no constants in code or CHECK constraints). Only external formats are fixed: 16-byte trace ids, 8-byte span ids, OTLP field numbers.
- Sketches below show structure and the important lines. They are not final code; the TDD plan (09) produces the real classes test-first.

---

## 2. `otlp-kafka-export-tracing-starter` v2

### 2.1 Responsibilities

1. Disable Spring Boot's own OTLP trace exporter and copy the sampling probability (unchanged from v1).
2. Export finished spans to Kafka as OTLP/protobuf, one record per trace, key = trace id (**changed**).
3. Add `tcs-searchable-attribute` headers for the searchable keys present in the record (**new**).
4. Provide `@TraceAttribute` (now repeatable) and `@TraceAttributes`, evaluated by `TraceAttributeInterceptor` (an AOP advisor) against the return value **and** the method arguments, setting typed values (**changed**).

### 2.2 Component diagram

```mermaid
flowchart LR
    subgraph app[Application JVM]
        bean[Service bean method<br/>@TraceAttribute / @TraceAttributes]
        aspect[TraceAttributeInterceptor]
        keys[SearchableAttributeKeys]
        span[Span.current&#40;&#41;]
        bsp[BatchSpanProcessor]
        exp[KafkaSpanExporter]
        enc[OtlpTraceRequestEncoder<br/>TraceRequestMarshaler]
        tpl[KafkaTemplate&lt;String, byte&#91;&#93;&gt;<br/>owned by the exporter]
    end
    bean -->|around advice| aspect
    aspect -->|setAttribute typed| span
    aspect -->|add key| keys
    span -->|on end| bsp --> exp
    exp --> enc
    exp -->|contains key?| keys
    exp --> tpl -->|record| kafka[(otlp-traces)]
```

### 2.3 Files

| File | Status | Purpose |
|---|---|---|
| `OtlpKafkaTracingEnvironmentListener` | unchanged (Javadoc added, own test class) | Disables Boot's OTLP exporter, copies sampling probability |
| `OtlpKafkaTracingAutoConfiguration` | changed | `byte[]` producer stack, `SearchableAttributeKeys` bean, advisor wiring |
| `OtlpKafkaTracingProperties` | changed | Adds `tracing.searchable-attribute-keys`; producer value serializer becomes `ByteArraySerializer` |
| `KafkaSpanExporter` | changed | Encodes OTLP, adds headers |
| `OtlpTraceRequestEncoder` | new | `Collection<SpanData>` → `ExportTraceServiceRequest` bytes |
| `SearchableAttributeKeys` | new | Thread-safe set of searchable keys |
| `TraceAttribute` | changed | `@Repeatable(TraceAttributes.class)`, new element `searchable` |
| `TraceAttributes` | new | Container annotation |
| `TraceAttributeInterceptor` (replaces `TraceAttributeAspect`) | changed | Advisor instead of an `@Aspect`; handles both annotations incl. interface-declared ones, arguments in SpEL, typed values |
| `TraceMessage`, `TraceMessageMapper` | **deleted** | Replaced by OTLP |

`pom.xml`: add `io.opentelemetry:opentelemetry-exporter-otlp-common` (version managed by Boot's OpenTelemetry BOM). Remove `tools.jackson.core:jackson-databind` if nothing else uses it. Test scope: add `io.opentelemetry.proto:opentelemetry-proto` 1.11.1-alpha for decoding in tests. The artifact version becomes `0.1.0-SNAPSHOT`. **As built:** the starter is the module `tcs-v2/otlp-kafka-export-tracing-starter` of the v2 reactor and inherits its parent POM; `aspectjweaver` is no longer a dependency (the interceptor is a plain Spring AOP advisor).

### 2.4 `OtlpTraceRequestEncoder` and `KafkaSpanExporter`

```java
package ru.aasmc.tracing.starter;

/** Encodes spans as the protobuf form of an OTLP {@code ExportTraceServiceRequest}. */
final class OtlpTraceRequestEncoder {

    private OtlpTraceRequestEncoder() {
    }

    static byte[] encode(Collection<SpanData> spans) {
        TraceRequestMarshaler request = TraceRequestMarshaler.create(spans);   // groups by resource, then scope
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(request.getBinarySerializedSize());
        try {
            request.writeBinaryTo(bytes);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);   // ByteArrayOutputStream never throws; kept for the signature
        }
        return bytes.toByteArray();
    }
}
```

```java
package ru.aasmc.tracing.starter;

/**
 * Exports each batch as one Kafka record per trace. The key is the trace id in lowercase hex, the value is an
 * OTLP/protobuf {@code ExportTraceServiceRequest}, and one {@value #SEARCHABLE_ATTRIBUTE_HEADER} header names each
 * searchable attribute key that occurs in the record's spans.
 */
public class KafkaSpanExporter implements SpanExporter {

    public static final String SEARCHABLE_ATTRIBUTE_HEADER = "tcs-searchable-attribute";

    private final KafkaTemplate<String, byte[]> kafkaTemplate;
    private final String topic;
    private final SearchableAttributeKeys searchableKeys;
    private final AtomicBoolean shutdown = new AtomicBoolean();

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        if (shutdown.get()) {
            return CompletableResultCode.ofFailure();
        }
        Map<String, List<SpanData>> spansByTrace = new LinkedHashMap<>();
        for (SpanData span : spans) {
            spansByTrace.computeIfAbsent(span.getTraceId(), ignored -> new ArrayList<>()).add(span);
        }
        List<CompletableResultCode> results = new ArrayList<>(spansByTrace.size());
        spansByTrace.forEach((traceId, traceSpans) -> results.add(exportTrace(traceId, traceSpans)));
        return CompletableResultCode.ofAll(results);
    }

    private CompletableResultCode exportTrace(String traceId, List<SpanData> spans) {
        try {
            ProducerRecord<String, byte[]> record = new ProducerRecord<>(topic, null, traceId, OtlpTraceRequestEncoder.encode(spans),
                    searchableKeyHeaders(spans));
            CompletableResultCode result = new CompletableResultCode();
            kafkaTemplate.send(record).whenComplete((metadata, exception) -> {
                if (exception == null) {
                    result.succeed();
                } else {
                    log.error("Failed to export trace {} to Kafka topic {}", traceId, topic, exception);
                    result.failExceptionally(exception);
                }
            });
            return result;
        } catch (RuntimeException exception) {
            log.error("Failed to export trace {} to Kafka topic {}", traceId, topic, exception);
            return CompletableResultCode.ofExceptionalFailure(exception);
        }
    }

    private List<Header> searchableKeyHeaders(List<SpanData> spans) {
        Set<String> present = new LinkedHashSet<>();
        for (SpanData span : spans) {
            span.getAttributes().forEach((key, value) -> {
                if (searchableKeys.contains(key.getKey())) {
                    present.add(key.getKey());
                }
            });
        }
        return present.stream()
                .<Header>map(key -> new RecordHeader(SEARCHABLE_ATTRIBUTE_HEADER, key.getBytes(StandardCharsets.UTF_8)))
                .toList();
    }

    // flush() and shutdown() unchanged from v1
}
```

Notes:

- **Key format.** `SpanData.getTraceId()` is already 32 lowercase hex characters, so the key equals the trace id string in logs and in the UI.
- **Why one record per trace and not one per batch.** A per-batch record would mix traces and could not be keyed by trace id; per-trace records keep all fragments of a trace in one partition and ordered (02 ADR-01).
- **Headers.** One header per key, repeated, so keys need no escaping. A record without searchable keys has no header.
- **Record size.** At most Boot's `management.opentelemetry.tracing.export.max-batch-size` (512) spans per record; ≈ 230 KB worst case at A2 sizes, below the 1 MiB default `max.request.size`.
- **Internal API guard.** `OtlpTraceRequestEncoderTests` decodes the bytes with `ExportTraceServiceRequest.parseFrom` and compares every field with the input `SpanData`. A Boot upgrade that changes `TraceRequestMarshaler` fails this test.

### 2.5 `SearchableAttributeKeys`

```java
package ru.aasmc.tracing.starter;

/** The attribute keys whose values the trace backend should index for search. */
public final class SearchableAttributeKeys {

    private final Set<String> keys = ConcurrentHashMap.newKeySet();

    public SearchableAttributeKeys(Collection<String> initialKeys) {
        keys.addAll(initialKeys);
    }

    public void add(String key) {
        keys.add(key);
    }

    public boolean contains(String key) {
        return keys.contains(key);
    }
}
```

The bean starts with:

1. `tcs.tracing.searchable-attribute-keys` (list, default empty), for keys set by other code, e.g. `Span.current().setAttribute` or an instrumentation;
2. `management.tracing.baggage.tag-fields` (bound with `Binder`), because Micrometer Tracing copies those baggage entries onto every span. This is the recommended way to carry `idp.auth_session_id` across services.

`TraceAttributeInterceptor` adds each key it sets whose annotation has `searchable = true` (the default). Keys are static strings in annotations, so the set stays small.

### 2.6 `@TraceAttribute`, `@TraceAttributes` and the interceptor

```java
package ru.aasmc.tracing.starter;

/**
 * Adds an attribute to the current span after the annotated method returns normally. The value is a SpEL
 * expression whose root object is the return value; {@code #result}, the arguments by name ({@code #clientId}),
 * by position ({@code #p0}, {@code #a0}) and {@code #args} are available as variables.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Repeatable(TraceAttributes.class)
public @interface TraceAttribute {

    String key();

    String value();

    /** Whether the trace backend indexes this attribute so that traces can be found by its value. */
    boolean searchable() default true;
}
```

```java
package ru.aasmc.tracing.starter;

/** Adds several attributes to the current span from one method; holds repeated {@link TraceAttribute}s. */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface TraceAttributes {

    TraceAttribute[] value();
}
```

**Why the element is `value`, not `values`.** Java accepts a container for `@Repeatable` only if its single array element is named `value` (JLS §9.6.3). With `value`, both forms work and mean the same:

```java
@TraceAttributes({
        @TraceAttribute(key = "user_id", value = "userId"),
        @TraceAttribute(key = "client_id", value = "#clientId")
})
public FirstFactorResult authenticate(String clientId, Credentials credentials) { … }

// equivalent: the compiler wraps repeated annotations into @TraceAttributes
@TraceAttribute(key = "user_id", value = "userId")
@TraceAttribute(key = "client_id", value = "#clientId")
public FirstFactorResult authenticate(String clientId, Credentials credentials) { … }
```

```java
package ru.aasmc.tracing.starter;

public class TraceAttributeInterceptor implements MethodInterceptor {

    private final Supplier<SearchableAttributeKeys> searchableKeys;   // resolved lazily, see the advisor bean
    private final SpelExpressionParser parser = new SpelExpressionParser();
    private final ParameterNameDiscoverer parameterNames = new DefaultParameterNameDiscoverer();
    private final Map<AnnotatedElementKey, MethodAttributes> attributesByMethod = new ConcurrentHashMap<>();

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        Object result = invocation.proceed();           // exceptions propagate; no attributes on failure
        Class<?> targetClass = AopUtils.getTargetClass(invocation.getThis());
        MethodAttributes attributes = attributes(invocation.getMethod(), targetClass);
        // parameter names come from the implementation method, which the annotations may not be declared on
        MethodBasedEvaluationContext context = new MethodBasedEvaluationContext(result, attributes.method(), invocation.getArguments(), parameterNames);
        context.setVariable("result", result);
        context.setVariable("args", invocation.getArguments());
        Span span = Span.current();
        for (CompiledAttribute attribute : attributes.compiled()) {
            attribute.applyTo(span, context, result);
        }
        return result;
    }

    private MethodAttributes attributes(Method method, Class<?> targetClass) {
        return attributesByMethod.computeIfAbsent(new AnnotatedElementKey(method, targetClass), ignored -> {
            Method specific = AopUtils.getMostSpecificMethod(method, targetClass);
            // TYPE_HIERARCHY search: also finds annotations declared on interface or superclass methods
            return new MethodAttributes(specific, AnnotatedElementUtils.findMergedRepeatableAnnotations(specific, TraceAttribute.class).stream()
                    .map(annotation -> new CompiledAttribute(annotation, parser.parseExpression(annotation.value())))
                    .toList());
        });
    }

    private record MethodAttributes(Method method, List<CompiledAttribute> compiled) {}

    private record CompiledAttribute(TraceAttribute annotation, Expression expression) {

        void applyTo(Span span, EvaluationContext context, Object result) { … }
    }
}
```

**Deviation (Phase 0 spike 0-15): an advisor, not an `@Aspect`.** An AspectJ `@annotation(…)` pointcut matches only annotations on the implementation method; an annotation declared on an interface method is never matched (verified with JDK and CGLIB proxies). The interceptor is therefore registered as an advisor whose pointcut checks inherited annotations:

```java
ComposablePointcut pointcut = new ComposablePointcut(new AnnotationMatchingPointcut(null, TraceAttribute.class, true))
        .union(new AnnotationMatchingPointcut(null, TraceAttributes.class, true));   // true = check interfaces and superclasses
new DefaultPointcutAdvisor(pointcut, new TraceAttributeInterceptor(searchableKeys));
```

With this pointcut, annotations on the class method, on the interface method, and the repeated form all work; `#paramName`, `#p0`, `#a0`, `#args` and `#result` resolve. The starter no longer needs AspectJ on the classpath.

`CompiledAttribute.applyTo` rules:

1. Evaluate the expression. If it yields `null`, set nothing.
2. If evaluation throws and the return value is `null` (e.g. `userId` on a `null` result), log at DEBUG and set nothing. Any other evaluation failure is logged at WARN with key, expression and method. Nothing is ever thrown to the caller (unchanged contract).
3. Set the attribute with its type:

   | Value | OTel call |
   |---|---|
   | `String`, `Enum`, any other object | `setAttribute(key, value.toString())` |
   | `Boolean` | `setAttribute(key, boolean)` |
   | `Long`, `Integer`, `Short`, `Byte` | `setAttribute(key, long)` |
   | `Double`, `Float` | `setAttribute(key, double)` |

4. If the annotation is `searchable`, add the key to `SearchableAttributeKeys` (before the span ends, so the exporter sees it).

Behaviour changes compared with v1, all compatible with existing usages:

- Methods returning `null` or `void` now get attributes from arguments (v1 skipped them entirely).
- Numbers and booleans keep their type (v1 stored every value as a string). The backend indexes a canonical text form, so search by `42` finds an int attribute 42 (04 §5.3).
- The attribute is still set on `Span.current()` at return time, i.e. the span that is current for the caller (typically the HTTP server span), not a new span.

**Correlation values that are secrets.** For `oauth.authorization_code` the IdP should hash in the expression, e.g. `value = "T(ru.example.idp.Hashes).sha256(authorizationCode)"` in the second-factor service and `value = "T(ru.example.idp.Hashes).sha256(#request.code)"` in the token endpoint. Both sides produce the same value, so linking still works, and the raw code never leaves the service.

### 2.7 Properties

**Deviation (Phase S review).** Spring Boot 4 deprecates `management.otlp.tracing.*` at level `error` (replacements under `management.tracing.export.otlp.*` and `management.opentelemetry.tracing.export.*`), so the starter moved to a namespace of its own, `tcs.tracing`, and its batching settings were dropped in favour of Boot's.

| Property | Default | Change |
|---|---|---|
| `tcs.tracing.enabled` | `true` | **renamed** from `management.otlp.tracing.export.enabled` |
| `tcs.tracing.topic` | `otlp-traces` | **renamed** from `management.otlp.topic` |
| `tcs.tracing.kafka.*` | idempotent producer, `acks=all`, max retries, `max.block.ms=5000` | **renamed** from `management.otlp.kafka.*`; serializers are fixed (`String`/`byte[]`); recommend `compression-type: zstd`. The `max.block.ms` default keeps an unreachable broker from blocking the export thread for Kafka's default 60 s per trace |
| `tcs.tracing.searchable-attribute-keys` | `[]` | **new** |
| `management.tracing.sampling.probability` | `1.0` while the starter exports (Boot's default 0.1) | the starter's own sampling property is gone; it sets Boot's at the lowest precedence |
| `management.opentelemetry.tracing.export.schedule-delay` / `timeout` / `max-queue-size` / `max-batch-size` | Boot's: 5 s / 30 s / 2048 / 512 | replace `management.otlp.tracing.export.*` |

### 2.8 Auto-configuration

**Deviation (Phase S review).** The starter registers no `BatchSpanProcessor`. Boot's `OpenTelemetryTracingAutoConfiguration` creates its own processor (`@ConditionalOnMissingBean`) before the starter's auto-configuration is processed, and that processor exports to every `SpanExporter` bean. The starter therefore only contributes the exporter, and Boot's span filters and batching apply. The Kafka producer is not a bean either: as a `SmartLifecycle` bean, Spring stopped it before the tracer provider exported its last spans. The exporter owns it and closes it in `shutdown()` (`ProducerFactory.reset()`).

```java
@Bean
@ConditionalOnMissingBean
public SearchableAttributeKeys searchableAttributeKeys(OtlpKafkaTracingProperties properties, Environment environment) {
    // tcs.tracing.searchable-attribute-keys ∪ management.tracing.baggage.tag-fields
}

@Bean
@ConditionalOnMissingBean
@ConditionalOnBooleanProperty(name = "tcs.tracing.enabled", matchIfMissing = true)
public KafkaSpanExporter kafkaSpanExporter(OtlpKafkaTracingProperties properties, SearchableAttributeKeys keys) {
    DefaultKafkaProducerFactory<String, byte[]> producerFactory = new DefaultKafkaProducerFactory<>(
            properties.getKafka().buildProducerProperties(), new StringSerializer(), new ByteArraySerializer());
    return new KafkaSpanExporter(new KafkaTemplate<>(producerFactory), properties.getTopic(), keys);
}

@Bean
@ConditionalOnMissingBean(name = "traceAttributeAdvisor")
@Role(BeanDefinition.ROLE_INFRASTRUCTURE)   // also applied when Boot falls back to InfrastructureAdvisorAutoProxyCreator (no AspectJ)
public static DefaultPointcutAdvisor traceAttributeAdvisor(ObjectProvider<SearchableAttributeKeys> searchableAttributeKeys) {
    ComposablePointcut pointcut = new ComposablePointcut(new AnnotationMatchingPointcut(null, TraceAttribute.class, true))
            .union(new AnnotationMatchingPointcut(null, TraceAttributes.class, true));
    // the advisor is created while post-processors are set up; resolve the registry once, on the first call
    return new DefaultPointcutAdvisor(pointcut,
            new TraceAttributeInterceptor(SingletonSupplier.of(searchableAttributeKeys::getObject)));
}
```

Further review changes:
- **Logging.** The exporter logs one WARN per failed batch, with the number of failed traces and the most specific cause. Per-trace stack traces are logged at DEBUG.
- **Fail fast on a version mismatch.** The exporter encodes an empty request in its constructor, so a mismatched OpenTelemetry SDK fails at start-up. A `LinkageError` during an export fails that export instead of killing the worker thread.
- **Unparsable expressions.** The interceptor logs an expression it cannot parse once, at WARN, and ignores it. The method's result is always returned.

### 2.9 Starter tests

| Test class | What it proves |
|---|---|
| `OtlpTraceRequestEncoderTests` | Bytes decode as `ExportTraceServiceRequest`; ids, times, kind, status, attributes of every type, events, links, resource and scope match the `SpanData`; spans of two resources produce two `ResourceSpans` |
| `KafkaSpanExporterTests` | One record per trace; key = trace id; headers only for searchable keys present; send failure and partial failure fail the result with one warning; shutdown flushes and closes the producer once |
| `SearchableAttributeKeysTests` | Initial keys, added keys, thread safety |
| `TraceAttributeInterceptorTests` | Single annotation; container; repeated form; arguments by name and position; `void` and `null` results; typed values; evaluation and parse failures are not thrown; `searchable = false` not registered; interface-declared annotations |
| `OtlpKafkaTracingAutoConfigurationTests` | Bean wiring; producer defaults; baggage tag fields become searchable; beans back off when user-defined; with Boot's tracing auto-configuration, Boot's processor feeds the exporter |
| `OtlpKafkaTracingEnvironmentListenerTests` | Boot's OTLP export off and full sampling by default while exporting; explicit properties win; nothing when export is disabled |

### 2.10 Demo application changes

**Deviation (Phase 7-0).** The independent `opentelemetry-demo` is a parent with exactly three executable services, each using the real starter and an explicit W3C propagator:

- `idp-service` exposes `GET /hello` and `POST /demo/login/first-factor`, `/second-factor`, `/token`, owns bounded login/code state and calls account/audit;
- `account-service` verifies synthetic credentials/OTP and calls audit;
- `audit-service` records bounded login/token events. T1 first-factor and T2 second-factor follow IdP → account → audit; T3 token exchange follows IdP → audit. All downstream RestClient hops propagate the current W3C trace.

The three top-level requests produce three traces linked by `idp.auth_session_id` and the SHA-256 `oauth.authorization_code`; typed `user_id`, `client_id`, `auth.factor` and non-indexed `otp.attempt` are demonstrated through annotations. Raw credentials, codes and tokens are never attributes or log messages.

The repository root Compose stack starts PostgreSQL/Kafka bootstrap, migrator, ingester, query-api, Keycloak, the three business services, UI and the business-workflow load generator. Real Keycloak + Chromium + API/DLQ/outage/finite-load verification is mandatory; MockMvc/MSW are not live proof. The root and demo READMEs contain the actual run/debug/cleanup commands.

---

## 3. `tc-ingester`

### 3.1 Responsibilities

- Consume `otlp-traces` in batches, decode OTLP, validate, map to rows.
- Choose the searchable attributes of each record (headers ∪ `tcs.indexing.additional-keys`).
- Write each poll batch in one transaction, idempotently; commit offsets afterwards.
- Publish undecodable records to `otlp-traces.dlq`.
- Skip records older than the retention window.
- Create partitions ahead and drop expired ones (one instance at a time).

### 3.2 Component diagram

```mermaid
flowchart TB
    subgraph tc-ingester
        listener[OtlpRecordListener<br/>@KafkaListener batch]
        service[IngestService<br/>@Transactional]
        decoder[OtlpRecordDecoder]
        selector[SearchableKeySelector]
        mapper[IngestBatchBuilder]
        cache[ResourceWriteCache]
        writer[SpanBatchWriter]
        dlq[DeadLetterPublisher]
        maint[PartitionMaintainer<br/>@Scheduled]
        window[RetentionWindow]
    end
    kafka[(otlp-traces)] --> listener --> service
    service --> decoder
    service --> mapper
    mapper --> selector
    mapper --> window
    service --> dlq --> dlqTopic[(otlp-traces.dlq)]
    service --> writer
    writer --> cache
    writer --> pg[(PostgreSQL primary)]
    maint --> pg
    maint --> window
```

### 3.3 Classes

| Package `…collector.ingest` | Class | Role |
|---|---|---|
| `kafka` | `OtlpRecordListener` | Batch listener; delegates to `IngestService`; on "no partition" ensures partitions and rethrows |
| `kafka` | `DeadLetterPublisher` | Sends original key/value with reason headers, waits for the ack |
| `kafka` | `IngesterKafkaConfiguration` | Container factory: batch, `AckMode.BATCH`, error handler, concurrency |
| `decode` | `OtlpRecordDecoder` | `byte[]` → `DecodedRecord` or `RejectedRecord(reason)` |
| `write` | `IngestBatchBuilder` | Decoded records → `IngestBatch` (resource, span, attribute rows) |
| `write` | `SpanBatchWriter` | Three `INSERT … SELECT FROM unnest(…) ON CONFLICT DO NOTHING` statements |
| `write` | `ResourceWriteCache` | Remembers resource hashes written recently, so each is upserted at most once per refresh interval |
| `partition` | `PartitionMaintainer` | Scheduled `ensure` and `drop` calls under an advisory lock |
| — | `IngestService` | Orchestrates one batch inside one transaction |
| — | `IngesterProperties` | `tcs.ingest.*`, `tcs.indexing.*`, `tcs.retention.*` |

Domain types used (05): `TraceId`, `SpanId`, `Span`, `AttributeValue`, `Resource`, `ResourceHash`, `SearchableKeys`, `IndexedValues`, `RetentionWindow`.

### 3.4 Kafka configuration

```yaml
spring:
  kafka:
    bootstrap-servers: ${KAFKA_BOOTSTRAP}
    consumer:
      group-id: tc-ingester
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.apache.kafka.common.serialization.ByteArrayDeserializer
      enable-auto-commit: false
      auto-offset-reset: earliest
      max-poll-records: 500
      properties:
        isolation.level: read_committed
        max.poll.interval.ms: 300000
        fetch.min.bytes: 1048576
        fetch.max.wait.ms: 200
    listener:
      type: batch
      ack-mode: batch
      concurrency: 8
management:
  tracing:
    export:
      otlp:
        enabled: false          # no self-tracing (02 ADR-10)
tcs:
  ingest:
    topic: otlp-traces
    dead-letter-topic: otlp-traces.dlq
    dead-letter-send-timeout: 10s
    retry-max-interval: 30s
    future-timestamp-tolerance: 5m
  indexing:
    additional-keys: []
    max-value-length: 256
    max-values-per-span: 64
  retention:
    window: 1h
    partition-width: 10m
    partitions-ahead: 30m
    drop-grace: 1m
    drop-lock-timeout: 2s
    maintenance-interval: 1m
    resource-refresh-interval: 10m
```

Error handler: `DefaultErrorHandler` with `ExponentialBackOff(initial 500 ms, multiplier 2, max interval = retry-max-interval)` and unlimited attempts. Decoding errors never reach it (they go to the DLQ inside the batch), so it only sees infrastructure failures (PostgreSQL down, DLQ publish failure) and retries the whole batch until it succeeds (02 §11.2).

### 3.5 Processing one poll batch

```java
@Transactional
public IngestResult ingest(List<ConsumerRecord<String, byte[]>> records) {
    Instant now = clock.instant();
    List<DecodedRecord> accepted = new ArrayList<>(records.size());
    for (ConsumerRecord<String, byte[]> record : records) {
        Instant receivedAt = Instant.ofEpochMilli(record.timestamp());
        if (retentionWindow.isExpired(receivedAt, now)) {
            expired++;                          // returned in IngestResult, not metered inside the transaction
            continue;
        }
        if (retentionWindow.isTooFarInFuture(receivedAt, now)) {
            deadLetters.publish(record, RejectionReason.FUTURE_TIMESTAMP, null);
            continue;
        }
        switch (decoder.decode(record.value())) {
            case DecodedRecord.Accepted decoded ->
                    accepted.add(decoded.withReceivedAt(receivedAt).withSearchableKeys(searchableKeys(record)));
            case DecodedRecord.Rejected rejected -> deadLetters.publish(record, rejected.reason(), rejected.detail());
        }
    }
    BuiltBatch built = batchBuilder.build(accepted);
    writer.write(built.batch());                // same transaction
    return IngestResult.of(records, built, expired);
}
```

Sequence: 07 SD-01. Offsets are committed by the container after `ingest` returns, i.e. after the commit. The listener calls `metrics.batchCommitted(result, duration, records)` only after the transactional proxy has committed; `IngestService` itself does not touch the meter registry.

### 3.6 Decoding and validation (`OtlpRecordDecoder`)

1. `ExportTraceServiceRequest.parseFrom(bytes)`. `InvalidProtocolBufferException` → reject `UNDECODABLE`.
2. For every span:
   - `trace_id` must be 16 bytes and not all zero; `span_id` 8 bytes and not all zero; `parent_span_id` empty or 8 bytes → else reject `INVALID_ID`.
   - `end_time_unix_nano ≥ start_time_unix_nano` → else reject `INVALID_TIME`.
3. A request with zero spans is accepted and writes nothing.
4. The whole record is rejected if any span is invalid. Partial acceptance would make DLQ re-drive ambiguous.

The record key is not trusted; ids come from the payload. A key that differs from the spans' trace ids only increments `tcs.ingest.key.mismatch`.

### 3.7 Building rows (`IngestBatchBuilder`)

For each `ResourceSpans`:

- `Resource` → `ResourceRow(hash, attributesJson, schemaUrl, receivedAt)`. The hash is the first 8 bytes of SHA-256 over the protobuf bytes of the `Resource` message followed by the schema URL, read as a signed `long` (02 ADR-11). `service.name` is read from its attributes (default `unknown_service`).
- For each `ScopeSpans` and `Span` → `SpanRow`: received_at, trace_id (`uuid`), span_id (`long`), parent_span_id (`Long` or null), trace_state, flags, name, kind, start/end nanos, status code and message, service name, resource hash, scope name/version/attributes, attributes/events/links as JSON (04 §5.2), dropped counts.
- For each span attribute whose key is searchable → `AttributeRow`s via `IndexedValues.of(value, maxValueLength)` (05 §3.4): strings as is, booleans `true`/`false`, ints in decimal, doubles in Java's shortest form, arrays one row per scalar element. Values longer than `max-value-length` are not indexed (`tcs.ingest.attributes.too.long`). At most `max-values-per-span` rows per span.

Rows are deduplicated inside the batch (the same span or resource twice in one poll) before writing. `ON CONFLICT DO NOTHING` would tolerate such duplicates, but the resource upsert uses `ON CONFLICT DO UPDATE`, which fails a statement that touches the same row twice (SQLSTATE `21000`).

### 3.8 `SpanBatchWriter`

Three statements per batch, in this order, all in the batch transaction (SQL in 04 §6):

1. `resource` upsert for hashes that `ResourceWriteCache` does not consider fresh;
2. `span` insert from `unnest` arrays;
3. `trace_attribute` insert from `unnest` arrays.

`unnest` with one array per column sends a 500-record batch (≈ 3 000 spans) as one statement per table. The benchmark (04 §10) compares it with `COPY` into a temporary table; switch only if `COPY` is clearly faster at peak.

`ResourceWriteCache` is a `ConcurrentHashMap<Long, Instant>` of hash → the `last_seen_at` last written. A hash is written again when the batch's newest `received_at` for it is more than `resource-refresh-interval` after the cached value. The comparison uses record time, not wall-clock time, so a consumer catching up on hours of backlog still refreshes `last_seen_at` as the record time advances, which the cleanup rule relies on (04 §7.3). The entry is recorded only after the transaction commits (`TransactionSynchronization.afterCommit`), so a rolled-back batch never leaves a cached hash without a row.

### 3.9 Dead-letter publishing

```java
void publish(ConsumerRecord<String, byte[]> record, RejectionReason reason, String detail) {
    ProducerRecord<String, byte[]> deadLetter = new ProducerRecord<>(deadLetterTopic, null, record.key(), record.value(), List.of(
            header("tcs-dlq-reason", reason.name()),
            header("tcs-dlq-exception", detail == null ? "" : detail),
            header("tcs-dlq-source-partition", Integer.toString(record.partition())),
            header("tcs-dlq-source-offset", Long.toString(record.offset()))));
    deadLetterTemplate.send(deadLetter).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
}
```

The send is synchronous so a DLQ outage fails the batch (retried) instead of losing the poison record. Re-delivery after a later database failure may publish the same poison record twice; DLQ consumers must tolerate duplicates.

### 3.10 `PartitionMaintainer`

```java
@Scheduled(fixedDelayString = "${tcs.retention.maintenance-interval}",
           initialDelayString = "${tcs.retention.maintenance-interval}")
public void maintain() {
    Instant now = clock.instant();
    // each step commits on its own: the drop holds ACCESS EXCLUSIVE on both parents until its commit
    underLock(() -> partitions.ensure(window.expiryBoundary(now), window.coverUntil(now), window.partitionWidth()));
    int dropped = underLock(() -> partitions.dropEndingBefore(window.dropBoundary(now), config.dropLockTimeout()));   // min(now − window − grace, expiry boundary)
    // per-table counters increment only after the drop transaction commits
    if (dropped > 0) {
        underLock(() -> {
            partitions.deleteResourcesLastSeenBefore(window.dropBoundary(now).minus(config.resourceRefreshInterval()));
            partitions.analyzeTables();                           // tc.analyze_data_tables(): parents and partitions
            return 0;
        });
    }
    // tcs.partitions.ahead reads coveredUntil() live at scrape and clamps exhausted coverage to zero
}

private int underLock(IntSupplier step) {                       // 0 when another instance holds the lock
    return transactionTemplate.execute(status -> partitions.tryLock() ? step.getAsInt() : 0);   // pg_try_advisory_xact_lock
}
```

- Runs on every ingester instance; the advisory lock lets one of them do the work.
- `config` holds the maintainer's own `tcs.retention.*` settings (`dropLockTimeout`, `resourceRefreshInterval`); they are not part of `RetentionWindow`.
- **Deviation (Phase 0 spikes 0-13, 0-16).** The drop holds `ACCESS EXCLUSIVE` on both parents until its transaction commits, and the `lock_timeout` it sets stays in force until then, so the three steps commit separately (each takes the advisory lock again). Resources are deleted only after a successful drop, so a drop that timed out never leaves live spans without their resource. `tc_ingester` cannot `ANALYZE` the tables (PostgreSQL only warns and skips them; `MAINTAIN` on the parents does not cover the partitions), so `analyzeTables()` calls the `SECURITY DEFINER` function `tc.analyze_data_tables()` (04 §4.2), which also analyzes every partition. That matters because auto-analyze is off together with autovacuum.
- It also runs once at start-up in `SmartLifecycle` phase 0, before listener containers start in their later default phase, so a fresh database gets partitions before the first poll. A maintenance failure aborts context refresh and prevents listener startup. The scheduler's initial delay equals the maintenance interval because the lifecycle bean owns the immediate run.
- `OtlpRecordListener` catches SQLSTATE `23514` ("no partition of relation … found for row"), calls `ensure` through the same `underLock` step and rethrows so the batch is retried. Concurrent `ensure` calls from several pods would otherwise race on the same partition name. Spring maps `23514` to `DataIntegrityViolationException`, like every other `23xxx` state, so the listener checks the SQLSTATE of the cause, not the exception type (spike 0-14).
- **Deviation (Phase 3, completed in Phase 4).** The maintainer exposes `boolean runOnce()` (true when this instance held the advisory lock and worked) instead of the sketched `maintain()`; Phase 4 adds the `@Scheduled` wiring, start-up lifecycle and metrics of §3.11. The cache method of §3.8 is `recordOnCommit(map)`: it registers the after-commit synchronization itself and fails outside a transaction.

- `dropEndingBefore` uses `RetentionWindow.dropBoundary`: `now − window − dropGrace`, capped at the expiry boundary so that a partition created with an earlier width, whose end may fall off the current grid, is never dropped while it still accepts records. `RetentionWindow.isExpired` rejects records older than the start of the partition containing `now − window`, so every partition that may be dropped ends at or before the expiry boundary and an insert never races a drop (04 §7.2, 05 §3.5).

### 3.11 Metrics

| Metric | Type | Tags |
|---|---|---|
| `tcs.ingest.records` | counter | `outcome` = accepted, expired, dead_letter |
| `tcs.ingest.spans`, `tcs.ingest.attributes` | counter | — |
| `tcs.ingest.attributes.too.long` | counter | — |
| `tcs.ingest.key.mismatch` | counter | — |
| `tcs.ingest.batch.duration` | timer | — |
| `tcs.ingest.batch.size` | distribution | — |
| `tcs.partitions.ahead` | gauge (seconds covered beyond now) | — |
| `tcs.partitions.dropped` | counter | `table` |

- **Deviation (Phase 4 review).** The ingest counters and the batch timer/summary measure successfully committed delivery attempts — at-least-once processing semantics — not unique inserted rows: a replay after a consumer-group reset re-counts the batch, while a failed transactional attempt counts nothing (the listener records metrics only after the transactional call returns). No delivery-receipt table is introduced.

---

## 4. `tc-query-api`

### 4.1 Responsibilities

- Trace by id, span by id, attribute search, attribute keys.
- Business operation definitions and operation lookup.
- JWT validation (`tcs.read` scope), ProblemDetail errors, OpenAPI.

### 4.2 Component diagram

```mermaid
flowchart TB
    subgraph tc-query-api
        tc[TraceController]
        sc[SearchController]
        bc[BusinessOperationController]
        assembler[TraceAssembler]
        search[AttributeSearch]
        summaries[TraceSummaries]
        linker[OperationLinker<br/>domain]
        links[TraceAttributeLinks<br/>persistence]
        defs[BusinessOperationDefinitions<br/>@ConfigurationProperties]
        reader[TraceReader]
    end
    tc --> assembler --> reader
    sc --> search --> summaries
    bc --> linker --> links
    bc --> defs
    bc --> summaries
    reader --> pg[(replica)]
    search --> pg
    links --> pg
    summaries --> pg
```

### 4.3 Endpoints

| Method | Path | Use case | Response |
|---|---|---|---|
| GET | `/api/v2/traces/{traceId}` | UC-05 | `TraceView` or 404 |
| GET | `/api/v2/spans/{spanId}` | UC-06 | `SpanMatches` (0…n) |
| GET | `/api/v2/traces?attr.{key}={value}&…&from=&to=&limit=&cursor=` | UC-07 | `TraceSearchPage` |
| GET | `/api/v2/attribute-keys` | UC-08 | `["auth.factor","client_id",…]` |
| GET | `/api/v2/business-operation-definitions` | UC-09 | `[BusinessOperationDefinitionView]` |
| GET | `/api/v2/business-operations/{definition}?key=&value=` | UC-09 | `BusinessOperationView` |
| GET | `/api/v2/traces/{traceId}/business-operations` | UC-10 | `[BusinessOperationView]` (one per definition the trace takes part in) |

Ids in paths are lowercase or uppercase hex (32 / 16 characters). Invalid → `400 INVALID_TRACE_ID` / `INVALID_SPAN_ID`.

### 4.4 DTOs

```java
public record TraceView(
        String traceId,
        TraceSummaryView summary,
        List<SpanView> spans,                 // ordered by start time
        Map<String, ResourceView> resources,  // by resource hash (hex), referenced from spans
        boolean truncated) {                  // more than tcs.query.max-spans-per-trace spans
}

public record TraceSummaryView(
        String traceId, String rootServiceName, String rootSpanName, boolean rootSpanFound,
        Instant start, Duration duration, int spanCount, int errorCount, List<String> serviceNames) {
}

public record SpanView(
        String spanId, String parentSpanId, String name, String kind, String serviceName,
        Instant start, long durationNanos, String statusCode, String statusMessage,
        List<AttributeView> attributes, List<EventView> events, List<LinkView> links,
        String resource, ScopeView scope, Instant receivedAt) {
}

public record AttributeView(String key, String type, Object value) {   // type: string|bool|int|double|array|kvlist|bytes
}                                                                      // int values are strings (JavaScript precision)

public record SpanMatches(String spanId, List<SpanMatch> matches) {
    public record SpanMatch(String traceId, String spanName, String serviceName, Instant start) {
    }
}

public record TraceSearchPage(List<TraceSummaryView> traces, String nextCursor) {
}

public record BusinessOperationView(
        String definition,
        List<String> primaryValues,           // values of the definition's first key in the operation
        Instant start, Instant end,
        boolean hasErrors,
        boolean truncated,                    // a walk limit was hit
        List<OperationTraceView> traces) {    // ordered by start
    public record OperationTraceView(TraceSummaryView summary, List<LinkingValue> linkingValues) {
    }
    public record LinkingValue(String key, String value, String spanId) {
    }
}
```

**Deviation (Phase 3).** Small precisions from the application-layer implementation:
- `AttributeView.type` gains `empty` for an OTLP value with no field set (stored as JSON `null`, 04 §5.2). `NaN` and infinite doubles are stored as JSON strings, so they read back as type `string`.
- The statement timeout of §4.10 is applied per read transaction with `set_config('statement_timeout', …, true)`, the parameterized form of `SET LOCAL`; SQLSTATE `57014` maps to `QueryTimeoutException`.
- `from` clamping needs the retention window on the query side; it binds the ingester's `tcs.retention.window` setting.
- `BusinessOperationView.start`/`end` are `null` when no stored trace belongs to the operation (UC-09 answers 200 with empty `traces`).
- A valid `from`/`to` range lying entirely before the retention window is not a client error (§4.7 pins only the clamping of `from`): it yields an empty page with the clamp warning; `INVALID_TIME_RANGE` is reserved for input the client actually inverted (explicit `from` not before explicit `to`).

### 4.5 Trace by id (`TraceAssembler`)

1. Parse the trace id (`TraceId.parse`).
2. `TraceReader.spans(traceId, limit = max-spans-per-trace + 1)` (04 §8.1): one query over all partitions, joined with `resource`.
3. Empty → 404 `TRACE_NOT_FOUND` with detail "not found within the retention window of 1 h".
4. Build the summary with `TraceSummary.of(spans)` (05 §4.1): root = the earliest span without a parent; if none (partial trace), the earliest span and `rootSpanFound = false`.
5. Map JSON columns to `AttributeView`s, keep resources once per hash.

### 4.6 Span by id

`TraceReader.tracesContainingSpan(spanId)` (04 §8.2) returns at most `max-span-matches` (default 10) rows. The UI opens the single match directly, or lists several (64-bit span ids can repeat across traces, though rarely).

### 4.7 Attribute search (`AttributeSearch`)

Request parsing:

- Every query parameter named `attr.<key>` is a criterion `(key, value)`; at least one is required (`400 NO_CRITERIA`), at most `max-criteria` (default 8).
- `from` / `to` (ISO-8601) are optional; default = the whole window. `from` earlier than the window is clamped and reported in a `Warning` response header.
- `limit` default 20, max `max-page-size` (default 100).
- `cursor` is an opaque base64url of the trace id of the last row of the previous page.

Execution (SQL in 04 §8.3):

1. Find traces having **all** criteria: one `trace_attribute` scan over `(key, value)` per criterion, grouped by trace with `HAVING count(DISTINCT (key, value)) = :criteria`.
2. Order by `trace_id DESC`, apply the cursor (`trace_id < :cursor`), `LIMIT limit + 1` to know whether there is a next page.

**Deviation (Phase 3 review).** The sort key is the trace id alone, not the earliest matching span start: matching-span aggregates mutate under late-arriving spans, which moved traces across the cursor and duplicated or lost them between pages. The id order is stable, so a late span cannot move an already matching trace across the cursor and duplicate it on a later page.
3. Load summaries for the page with one grouped query over `span` (04 §8.4).

A non-selective criterion (e.g. only `auth.factor=SMS`) scans many index entries; the statement timeout (`tcs.query.statement-timeout`, 5 s) bounds it, and the UI recommends adding a second criterion.

### 4.8 Attribute keys

Skip scan over the `(key, value, …)` index with a recursive CTE (04 §8.5). Cached for `attribute-keys-cache-ttl` (default 30 s).

### 4.9 Business operations

#### 4.9.1 Configuration

```yaml
tcs:
  business-operations:
    max-traces: 200          # per operation
    max-rounds: 8            # breadth-first rounds
    definitions:
      - name: idp.login
        description: One end-user login at the IdP — password, second factor, code-to-token exchange
        keys:                # the first key is the primary key
          - idp.auth_session_id
          - oauth.authorization_code
```

Bound to `BusinessOperationProperties` (`@Validated`): names unique and non-blank, each definition has at least one key, keys unique inside a definition. Invalid configuration fails start-up. Every key must also be searchable on the producer side (02 ADR-05); the definitions endpoint marks keys that have not been seen in the window (`seenInWindow = false`) to make misconfiguration visible.

#### 4.9.2 The walk

`OperationLinker` is a domain service (05 §4.3) with a port:

```java
public interface CorrelationLookup {

    /** Traces carrying any of the given key values. */
    Set<TraceId> tracesWith(Collection<KeyValue> values, int limit);

    /** The given keys' values on the given traces. */
    List<Correlation> valuesOf(Collection<TraceId> traces, Collection<String> keys);
}
```

```text
link(definition, start):                      start = a trace id, or a (key, value) of the definition
    knownTraces = {}             correlations = []
    newValues   = start is a value ? {start value} : {}     (rejected unless its key is one of the definition's)
    knownValues = newValues
    if start is a trace:                                     not a round
        found = lookup.valuesOf({start trace}, definition.keys)
        correlations += found;  newValues = knownValues = values(found)
        if newValues not empty: knownTraces = {start trace}   a start trace without the definition's values is not part of the operation
    for round in 1..maxRounds:
        if newValues not empty:
            newTraces = lookup.tracesWith(newValues, maxTraces + 1) − knownTraces
        overLimit = |knownTraces| + |newTraces| > maxTraces
        if overLimit: newTraces = the (maxTraces − |knownTraces|) smallest ids of newTraces
        if newTraces empty: return (knownTraces, correlations, truncated = overLimit)
        knownTraces ∪= newTraces
        found = lookup.valuesOf(newTraces, definition.keys)
        correlations += found
        newValues = values(found) − knownValues;  knownValues ∪= newValues;  newTraces = {}
        if overLimit or newValues empty: return (knownTraces, correlations, truncated = overLimit)
    return (knownTraces, correlations, truncated = true)          rounds exhausted with values left to follow
```

**Deviation (Phase 1).** Compared with the first sketch: the starting value counts as known, so round 2 does not ask for it again; correlations accumulate over all rounds (the sketch returned only the last round's); at the trace limit the walk keeps the smallest new ids and still loads their values, so the cut is deterministic and every returned trace has its linking values.

- `tracesWith` → 04 §8.6 query 1; `valuesOf` → query 2.
- The IdP example from `as-777` takes two rounds: `as-777` → {T1, T2}, whose values add the code; the code → {T3}, which adds no new value.
- Arrival order does not matter: whichever of T2 and T3 arrived first, the walk at query time sees both.
- `primaryValues` = the distinct values of the definition's first key; normally one.

#### 4.9.3 Operations of a trace

`GET /traces/{traceId}/business-operations` runs the walk for every definition, starting at the trace, and returns those with more than zero linking values. With a handful of definitions this is a few queries.

### 4.10 Timeouts, connections, caching

| Setting | Default |
|---|---|
| `tcs.query.statement-timeout` | 5 s (set per transaction with `SET LOCAL statement_timeout`) |
| `tcs.query.max-spans-per-trace` | 10 000 |
| `tcs.query.max-span-matches` | 10 |
| `tcs.query.max-criteria` / `max-page-size` | 8 / 100 |
| `tcs.query.clock-skew-allowance` | 1 min (used when mapping `from` to a `received_at` lower bound) |
| Datasource | read replica; `tcs.query.fallback-datasource` = primary, used when the replica health check fails |
| Hikari | `maximum-pool-size` 10 per pod |

Statement timeouts map to `503 QUERY_TIMEOUT` with a hint.

### 4.11 Errors

RFC 9457 `ProblemDetail` with a `code` property:

| HTTP | `code` | When |
|---|---|---|
| 400 | `INVALID_TRACE_ID`, `INVALID_SPAN_ID` | Bad hex or length |
| 400 | `NO_CRITERIA`, `TOO_MANY_CRITERIA`, `INVALID_TIME_RANGE`, `INVALID_CURSOR` | Search parameters |
| 400 | `KEY_NOT_IN_DEFINITION` | Operation lookup with a foreign key |
| 404 | `TRACE_NOT_FOUND`, `UNKNOWN_DEFINITION` | — |
| 401 / 403 | — | Missing token / missing `tcs.read` |
| 503 | `QUERY_TIMEOUT` | Statement timeout |

### 4.12 Security

```yaml
spring:
  security:
    oauth2:
      resourceserver:
        jwt:
          issuer-uri: ${OIDC_ISSUER}
tcs:
  security:
    required-scope: tcs.read
    cors-allowed-origins: [https://tcs.example.org]
```

`SecurityFilterChain`: every `/api/**` requires `SCOPE_tcs.read`; `/actuator/health/**` is public; `/actuator/prometheus` is restricted to the cluster network.

### 4.13 OpenAPI

springdoc generates `/v3/api-docs`; the UI generates its client from it in the build (§6.4).

**Deviation (Phase 5).** As built:
- §4.10: the replica/primary routing is `ReplicaFirstDataSource` behind `tcs.query.fallback-datasource.url`; the replica pool binds `spring.datasource.hikari.*`, the primary pool `tcs.query.fallback-datasource.hikari.*`, and the router is the `@Primary` `DataSource`. The replica health check (connection validation) is cached for `tcs.query.fallback-health-cache-ttl` (default 5 s). The statement timeout is applied per read transaction with `set_config('statement_timeout', …, true)` (parameterized `SET LOCAL`).
- §4.12: the prometheus restriction uses `tcs.security.prometheus-allowed-cidrs` (list of CIDRs; empty denies everyone, deployment sets the cluster networks); the endpoint is exposed via `management.endpoints.web.exposure.include: health,prometheus` with `micrometer-registry-prometheus`. CORS allows GET with `Authorization`/`Content-Type` headers from `tcs.security.cors-allowed-origins` and exposes the `Warning` header so cross-origin clients see search relaxations; a disallowed origin is rejected with 403 by the CORS filter.
- §4.13: what springdoc cannot derive from code is added by an `OpenApiCustomizer`: the `x-attr-criteria` extension on `GET /traces` (prefix `attr.`, string value schema, at least one criterion, a repeated parameter value is a separate AND-ed criterion, exact duplicates count once), a shared `ProblemDetail` schema with the `code` property, the actual 400/404/503 responses per operation, and the `Warning` response header on search. The document pins a relative server URL `/` (the generated one would embed the random port) and is committed byte-for-byte at `tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml`; a test fails on any drift.
- Search criteria arrive as repeated `attr.<key>=<value>` query parameters; every value of every parameter becomes a criterion (values of one key are AND-ed across the trace's spans).
- ProblemDetail responses carry `title` = the code and `detail` = the exception message.

---

## 5. `tc-schema-migrator`

Unchanged in role from v1: a Spring Boot application with Liquibase that runs as a Kubernetes Job before each rollout, connects as `tc_migrator` (a member of `tc_owner`) and exits.

- Changelog in module `tc-schema-changelog` (04 §4). Since v1 was never deployed, the v1 changelogs are replaced, not migrated.
- After the changelog it calls `tc.ensure_partitions(now − window, now + ahead, width)` once, so the first ingester start does not race on an empty schema.
- Roles (`tc_owner`, `tc_migrator`, `tc_ingester`, `tc_query`) are created by infrastructure code; the changelog only grants (04 §12).

---

## 6. `tc-ui`

### 6.1 Stack

React 19, TypeScript 5, Vite, React Router, TanStack Query, `oidc-client-ts` (Authorization Code + PKCE), `openapi-typescript` + `openapi-fetch` for the generated client. No component framework is required; a small set of styled components keeps the bundle small.

### 6.2 Routes

| Route | Page | API |
|---|---|---|
| `/` | Search: trace id, span id, or attribute rows (key autocomplete + value), optional time range | `GET /traces/{id}`, `GET /spans/{id}`, `GET /traces?attr…`, `GET /attribute-keys` |
| `/traces/:traceId?span=:spanId` | Trace view: header summary, waterfall, span details drawer (attributes, events, links, resource), "Business operations" chips | `GET /traces/{id}`, `GET /traces/{id}/business-operations` |
| `/operations/:definition?key=&value=` | Business operation timeline: traces as bars on a shared time axis, linking values per trace, error marks, truncation banner | `GET /business-operations/{definition}` |

### 6.3 Component tree

```text
App
├─ AuthProvider (oidc-client-ts)
├─ QueryClientProvider
└─ Router
   ├─ SearchPage
   │  ├─ IdSearchBox            (detects 32 vs 16 hex characters)
   │  ├─ AttributeCriteriaForm  (rows of KeySelect + ValueInput)
   │  └─ TraceResultsTable      (keyset "Load more")
   ├─ TracePage
   │  ├─ TraceHeader
   │  ├─ BusinessOperationChips
   │  ├─ Waterfall              (virtualised rows, depth from parentSpanId)
   │  └─ SpanDetailsDrawer
   └─ OperationPage
      ├─ OperationHeader        (definition, primary values, duration, errors, truncated)
      └─ OperationTimeline      (one bar per trace, linking values as tags)
```

### 6.4 Build and delivery

`npm run generate-api` (from the query API's OpenAPI document checked into the repo), `npm run build`, nginx image serving `dist/` with `try_files … /index.html`. Configuration (API base URL, OIDC issuer, client id) is injected at container start into `/config.json`.

---

## 7. Cross-cutting

### 7.1 Maven layout (TCS reactor)

```text
trace-collector (pom)
├─ tc-domain             plain Java 25: ids, attributes, spans, summaries, retention window, searchable keys, operation linker
├─ tc-schema-changelog   Liquibase changelogs (resources only)
├─ tc-persistence        JDBC adapters: SpanBatchWriter, PartitionRepository, TraceReader, AttributeSearchRepository, TraceAttributeLinks
├─ tc-test-infra         Testcontainers PostgreSQL 18.7 + Kafka 4.2.2, WireMock (OIDC JWKS), test clock, probes
├─ tc-schema-migrator    Liquibase job
├─ tc-ingester           Kafka adapter, OTLP decoding (opentelemetry-proto), partition maintainer
└─ tc-query-api          REST adapter, security, OpenAPI
tc-ui                    npm project (not a Maven module)
```

Removed v1 modules: `tc-enricher`, `tc-control-plane`, `tc-maintenance`, `tc-kafka-support`. The OTLP decoder lives in `tc-ingester` because nothing else needs `protobuf-java`.

Dependency rule (ArchUnit): `tc-domain` depends on nothing but the JDK; `tc-persistence` depends on `tc-domain`; services depend on both; no service depends on another service.

### 7.2 Testing strategy

The v1 rules (v1 09 §0.3) stay:

- `tc-domain`: plain JUnit `*Test`, no Spring.
- Everything else: full-context `@SpringBootTest` named `*IT`, PostgreSQL and Kafka only through Testcontainers, external HTTP only through WireMock, no `@MockitoBean`.
- The starter keeps its own lighter tests (no broker needed), plus one Testcontainers-based contract test with Kafka in the E2E phase.

Test pyramid per module and the TDD order are in 09.

### 7.3 Build and runtime

- `mvn verify` runs surefire, failsafe, Spotless (Palantir) and JaCoCo; the compiler uses `-Werror`.
- OCI images with `spring-boot:build-image`; JVM flags `-XX:MaxRAMPercentage=75`.
- Virtual threads on for the query API (`spring.threads.virtual.enabled=true`); the ingester's listener threads are platform threads managed by the container.
