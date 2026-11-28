# otlp-kafka-export-tracing-starter

A Spring Boot 4.1 starter for services that send their traces to the Trace Collector System (TCS). It replaces Spring Boot's OTLP HTTP/gRPC trace export with export to Kafka, and lets service methods add span attributes declaratively.

## Use

```xml
<dependency>
    <groupId>ru.aasmc</groupId>
    <artifactId>otlp-kafka-export-tracing-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

```yaml
tcs:
  tracing:
    enabled: true                            # default; false turns the Kafka export off
    topic: otlp-traces                       # default
    searchable-attribute-keys: [tenant]      # keys set by other code that TCS should index
    kafka:                                   # a full Spring Boot Kafka configuration, independent of spring.kafka
      bootstrap-servers: kafka:9092
      producer:
        compression-type: zstd               # recommended
        properties:
          max.block.ms: 5000                 # default; how long a send waits for an unreachable broker

management:
  tracing:
    sampling:
      probability: 1.0                       # the starter's default; Spring Boot's own default is 0.1
  opentelemetry:
    tracing:
      export:                                # Spring Boot's batch span processor, which feeds the Kafka exporter
        schedule-delay: 5s
        max-batch-size: 512
        max-queue-size: 2048
        timeout: 30s
```

While `tcs.tracing.enabled` is `true`, the starter sets two defaults:
- `management.tracing.export.otlp.enabled=false`, which switches Spring Boot's own OTLP exporter off;
- `management.tracing.sampling.probability=1.0`.

Both have the lowest precedence, so explicit application values win.

**How export works.** The starter registers a `KafkaSpanExporter` bean. Spring Boot's batch span processor exports to every `SpanExporter` bean, so Boot's batching properties and span filters apply.

**The producer.** It is idempotent with `acks=all`, and separate from any application `KafkaTemplate`. The exporter owns it and closes it on shutdown, after the last spans have been sent.

**Replacing beans.** The application can define its own `KafkaSpanExporter`, `SearchableAttributeKeys` or `traceAttributeAdvisor` bean.

**Version alignment.** The encoder is the OpenTelemetry SDK's internal `TraceRequestMarshaler`. Use the OpenTelemetry version that the starter's Spring Boot version manages. The exporter encodes an empty request at start-up, so a mismatch fails then instead of on every export.

## Wire contract

| Part | Content |
|---|---|
| Topic | `tcs.tracing.topic` (default `otlp-traces`) |
| Key | The trace id: 32 lowercase hex characters (UTF-8 string) |
| Value | An OTLP/protobuf `ExportTraceServiceRequest` (`opentelemetry/proto/collector/trace/v1`) holding the spans of **one** trace from one export batch, grouped by resource and then by instrumentation scope. It is produced by the OpenTelemetry SDK's own encoder, so it matches what the SDK's OTLP exporter sends. The bytes also parse as `TracesData`. |
| Header `tcs-searchable-attribute` | Repeated: one header per searchable attribute key that occurs in the record's span attributes; the value is the key in UTF-8. Absent when no searchable key occurs. |

A trace whose spans finish in different export batches arrives in several records with the same key, and therefore on the same partition and in order. An OpenTelemetry Collector `kafkareceiver` with `encoding: otlp_proto` can read the topic as it is.

**Searchable keys** are:
- the keys of `@TraceAttribute` annotations with `searchable = true`, the default;
- `tcs.tracing.searchable-attribute-keys`;
- `management.tracing.baggage.tag-fields`, because Micrometer Tracing copies those baggage entries onto every span.

TCS indexes only the values of searchable keys. Every attribute is still stored with its span.

## `@TraceAttribute` and `@TraceAttributes`

After the annotated method returns normally, each annotation evaluates a SpEL expression and sets the result on the current span (`Span.current()`, typically the HTTP server span).

```java
@TraceAttributes({
        @TraceAttribute(key = "user_id", value = "userId"),                        // property of the return value
        @TraceAttribute(key = "idp.auth_session_id", value = "#sessionId"),        // argument by name
        @TraceAttribute(key = "oauth.authorization_code",
                        value = "T(com.example.Hashes).sha256(authorizationCode)"), // never export secrets in clear
        @TraceAttribute(key = "otp.attempt", value = "#attempt", searchable = false) // stored, not indexed
})
public SecondFactorResult verify(String sessionId, String otp, int attempt) { … }

// the same, repeated form
@TraceAttribute(key = "user_id", value = "userId")
@TraceAttribute(key = "idp.auth_session_id", value = "#sessionId")
public SecondFactorResult verify(String sessionId, String otp, int attempt) { … }
```

- **Expression context.** The root object is the return value. The variables are:
  - `#result`;
  - arguments by name (`#sessionId`; Spring Boot's Maven parent compiles with `-parameters`);
  - arguments by position (`#p0`, `#a0`);
  - `#args`.
- **Typed values.**
  - `String`, `boolean`, integral numbers (as `long`) and floating-point numbers (as `double`) keep their type.
  - Enums and any other value are set as `toString()`.
  - A `null` value sets nothing.
- **Where the annotation may be declared.** On the bean's method, or on the interface or superclass method it implements. The bean must be a Spring bean that Spring AOP can proxy: self-invocation is not intercepted.
- **Failures never reach the caller.**
  - If the method throws, no attribute is set and the exception propagates unchanged.
  - If the method returns `null` or is `void`, expressions on the result are skipped (DEBUG log); argument expressions still apply.
  - Any other evaluation error is logged at WARN with the key, the expression and the method; the other attributes are still set.
- **The container's element is `value`, not `values`.** Java requires that name for the container of a repeatable annotation.

## Build

The module is part of the TCS v2 reactor and inherits its parent POM (`ru.aasmc:trace-collector`). From `tcs-v2/`:

```bash
mvn verify -pl otlp-kafka-export-tracing-starter                    # tests (*Tests, no broker), Spotless, JaCoCo
mvn install -pl otlp-kafka-export-tracing-starter -am -DskipTests   # into ~/.m2, with the parent POM
```
