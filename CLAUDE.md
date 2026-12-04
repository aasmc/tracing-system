# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

Autonomy (user instruction, 2026-12-03): execute the remaining implementation plan without human phase-gate review. Independent code review, acceptance, verification and commits remain mandatory automated gates; stop only for a genuine external blocker or plan completion.

## Layout

The root is a git repo (branch `v2`); `opentelemetry-demo/` and `otlp-kafka-export-tracing-starter/` are git-ignored. It holds two Trace Collector System (TCS) reactors plus two independent Maven projects (Spring Boot 4.1.x, Java 25, Jackson 3 under `tools.jackson.*`):

- `tcs-v2/` — **current** TCS reactor (`ru.aasmc:trace-collector:0.1.0-SNAPSHOT`, `pom.xml` + `tc-*/`), the backend that consumes the `otlp-traces` topic. Design: `agent/design-v2/01…08`; plan and progress: `agent/design-v2/09-implementation-plan.md` (Phases 0, S, 1, 2, 3, 4, 5 and 6 done, results in §10.1–§10.9; Phase 7-0 full Docker Compose demo and README accepted in §10.10; next is Phase 7-1, the Java full-stack E2E).
- `tcs-v1/` — the superseded v1 reactor, frozen at slice 2d-2b (`agent/design-v1/01…09`). Do not develop it further; it is a source to copy reusable code and tests from.

The two projects below (apart from the v2 starter, which is a `tcs-v2` module) are **not** reactor modules.

- `tcs-v2/otlp-kafka-export-tracing-starter/` — **current** starter (0.1.0-SNAPSHOT), a module of the v2 reactor: exports spans to Kafka as OTLP/protobuf. Its README is the wire contract.
- `otlp-kafka-export-tracing-starter/` — the v1 starter (0.0.1-SNAPSHOT, custom JSON `TraceMessage`), frozen; nothing uses it any more.
- `opentelemetry-demo/` — a minimal web app that consumes the starter (`ru.aasmc:otlp-kafka-export-tracing-starter:0.1.0-SNAPSHOT` from the local Maven repo), with the IdP login demo endpoints `POST /demo/login/{first-factor,second-factor,token}`, plus `docker-compose.yml` for a single-node KRaft Kafka on `localhost:9092`. It has its own git repository.
- `agent/` — the English TCS design documents: `design-v2/` (current: plain OTLP, one-hour retention, no enrichment) and `design-v1/` (superseded), each with 01…08 and a TDD implementation plan 09. v1 superseded the earlier Russian-language reports (formerly `opentelemetry-demo/reports/`).

## Commands

```bash
# TCS v2 reactor. Needs Docker: every *IT starts Testcontainers (postgres:18.7, apache/kafka:4.2.2)
cd tcs-v2
mvn verify                                             # surefire *Test (tc-domain), failsafe *IT, Spotless check, JaCoCo
mvn spotless:apply                                     # format (Palantir Java Format); verify fails on unformatted code
mvn verify -pl tc-test-infra -Dit.test=WireMockIT      # single integration test class
```

TCS testing rules (09 §0.3): `tc-domain` tests are plain JUnit (`*Test`, no Spring); every other test is a full-context `@SpringBootTest` named `*IT`, using the module's variant of `@TcIntegrationTest` from `tc-test-infra` (`ru.aasmc.tracing.testinfra`); no `@MockitoBean`; PostgreSQL/Kafka only via Testcontainers, external HTTP only via WireMock. Compiler runs with `-Werror`.

Code rules: write only what a current test or caller needs (KISS, DRY, YAGNI). Javadoc must be self-contained — never cite ADRs, design-doc sections, use cases or plan items; keep test ids out of `@DisplayName`. Comments and Javadoc are written in Russian (identifiers, logs and exception messages stay English). These rules apply to tests and test infrastructure too: constructor injection, no `Optional` parameters/fields/record components, and multi-line text blocks. JDBC: `NamedParameterJdbcTemplate` with named parameters only — no raw `JdbcTemplate`, no `?` placeholders, no bare `jdbc.execute(...)`. Full list: `agent/orchestration/CONVENTIONS.md`.

Only `opentelemetry-demo` has a Maven wrapper; the starter is built with a system `mvn` (or `../opentelemetry-demo/mvnw -f pom.xml`).

```bash
# Starter (v2, from tcs-v2/): test, and install into ~/.m2 with the parent POM (required before the demo sees changes)
mvn verify -pl otlp-kafka-export-tracing-starter
mvn install -pl otlp-kafka-export-tracing-starter -am -DskipTests
mvn test -pl otlp-kafka-export-tracing-starter -Dtest=KafkaSpanExporterTests             # single test class
mvn test -pl otlp-kafka-export-tracing-starter -Dtest=KafkaSpanExporterTests#methodName  # single test method

# Demo parent + exactly three business modules (IdP, account, audit)
cd opentelemetry-demo
./mvnw verify                                          # Surefire + Failsafe, Spotless, JaCoCo, jars
./mvnw spotless:apply

# Full Compose stack and isolated live gate (from the repository root)
cd ..
docker compose up --build -d
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7    # fresh evidence directory; traps clean up its own project
```

Starter tests (`*Tests`, surefire) need no broker: `ApplicationContextRunner` with an unreachable bootstrap server, or `RecordingKafkaTemplate` over Kafka's `MockProducer`.

## Starter architecture (v2)

All code is in `ru.aasmc.tracing.starter` (`tcs-v2/otlp-kafka-export-tracing-starter`). The flow spans several files:

1. **`OtlpKafkaTracingEnvironmentListener`** (registered via `META-INF/spring.factories`, runs at `ApplicationEnvironmentPreparedEvent`) — when `tcs.tracing.enabled` is true (default), adds a lowest-precedence property source with `management.tracing.export.otlp.enabled=false` (disabling Boot's built-in OTLP exporter) and `management.tracing.sampling.probability=1.0`.
2. **`OtlpKafkaTracingAutoConfiguration`** (registered via `AutoConfiguration.imports`) — a `KafkaSpanExporter` bean (gated on `tcs.tracing.enabled`) with a producer it owns and closes on shutdown (deliberately not a bean, so Spring's lifecycle cannot stop it before the last export); `SearchableAttributeKeys`; and the static, infrastructure-role `traceAttributeAdvisor` (always on). Spring Boot's own `BatchSpanProcessor` feeds the exporter (batching via `management.opentelemetry.tracing.export.*`); the starter registers no processor. Every bean backs off when the application defines its own.
3. **`OtlpKafkaTracingProperties`** — prefix `tcs.tracing` (Boot 4 deprecates `management.otlp.tracing.*`): `enabled`, `topic` (default `otlp-traces`), `searchable-attribute-keys`, and `kafka.*`, a full nested `KafkaProperties` independent of `spring.kafka.*` (idempotent, `acks=all`, max retries, `max.block.ms=5000`).
4. **`KafkaSpanExporter`** + **`OtlpTraceRequestEncoder`** — the wire contract: one record per trace per batch, key = trace id (32 lowercase hex), value = OTLP/protobuf `ExportTraceServiceRequest` encoded by the SDK's internal `TraceRequestMarshaler`, one `tcs-searchable-attribute` header per searchable key present. `OtlpTraceRequestEncoderTests` decodes with `opentelemetry-proto` and guards against SDK changes. Changing this changes what `tc-ingester` decodes.
5. **`SearchableAttributeKeys`** — thread-safe key set: configured keys, `management.tracing.baggage.tag-fields`, and keys registered by the interceptor.
6. **`@TraceAttribute` (repeatable) / `@TraceAttributes` + `TraceAttributeInterceptor`** — an advisor (not an `@Aspect`: AspectJ's `@annotation` does not see interface-declared annotations) with `AnnotationMatchingPointcut(…, checkInherited = true)`. After a normal return it evaluates SpEL (root = result, `#result`, `#paramName`, `#p0`/`#a0`, `#args`) and sets typed attributes on `Span.current()`; searchable keys are registered. Evaluation failures are logged, never thrown.
