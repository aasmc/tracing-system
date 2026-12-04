# Report 7-2 — OpenTelemetry Collector compatibility E2E

**Status:** DONE (real Collector container decodes real starter records; acceptance findings fixed; full `-am` verify green)

## What exists now

- **`CollectorCompatibilityE2EIT`** (`tc-ingester`, full-context `@IngesterIT`) proves the starter/Collector wire contract end to end: a record with OTLP/protobuf `ExportTraceServiceRequest` bytes, a 32-hex trace-id key and `tcs-searchable-attribute` headers is produced to the shared Testcontainers Kafka topic `otlp-traces`, and a real official OpenTelemetry Collector container with the Kafka receiver in `otlp_proto` encoding decodes it. No mocks in the Kafka→Collector consumption path — broker, receiver, pipeline and exporter are all real. (The record bytes are built by the encoding fixture, which drives the real starter exporter against an in-JVM `MockProducer`; the produced bytes/key/headers are then sent to the real broker unchanged.)
- **Image:** `otel/opentelemetry-collector-contrib:0.166.0` (pinned; the Kafka receiver component ships only in the contrib distribution — the core image does not provide it). Pull verified against Docker Hub (multi-arch, incl. arm64); first pull ~6 s, cached afterwards.
- **Collector config** (passed via `Transferable`, no host temp files): receiver `kafka` with `brokers: [kafka:29094]`, unique `group_id` per run, `initial_offset: earliest`, `traces.topics: [otlp-traces]`, `traces.encoding: otlp_proto`; pipeline `traces` → `debug` exporter with `verbosity: detailed`. Broker auto-topic-creation stays off; the topic is created by the fixture.
- **Networking:** `TcContainers` gained a fixed-name shared docker network `tcs-v2-e2e` (created idempotently, survives JVM runs like the reused containers) and the shared Kafka container joined it with an extra listener `kafka:29094` (`withListener` auto-registers the `kafka` alias). Host-side test access via `getBootstrapServers()` is unchanged. `TcContainers.e2eNetwork()` / `kafkaE2eBootstrapServers()` are the public accessors.
- **Assertions (bounded, no fixed sleeps):** wait for `Everything is ready` (startup timeout 5 min), then Awaitility (max 2 min) until the debug exporter prints the produced trace id; then assert the logs contain the span id, span name `op-<spanId>`, `service.name=test-service` and the record's attribute value, and that no log line carries an `error`/`fatal`/`panic`/`dpanic` level (zap console format) — i.e. no consumer/processor/exporter failures, not just a successful startup line. The collector is stopped in `finally`.

## Acceptance fixes (independent review REJECT → fixed)

- **Stale-record hazard removed.** The first version used constant trace/span ids and a constant attribute value; with `initial_offset: earliest` on the reused broker, old records from previous runs sit in the topic and could satisfy the assertions without the current record being consumed. Trace id, span id and the attribute value are now unique per run (UUID-derived), and every assertion targets exactly those unique values — a pass is only possible on the record produced by the current run.
- **Self-sufficient Javadoc.** The class Javadoc now states the wire contract (OTLP/protobuf value, 32-hex trace-id key, searchable-key headers) and what the test proves, without depending on a design-document section as the only explanation.
- **Report wording.** "No mocks anywhere in the path" was inaccurate (the encoding fixture uses `MockProducer`); corrected above.

## Version deviation (documented, no production defect)

- Upstream renamed the receiver's config **type** from `kafkareceiver` to `kafka`: in 0.166.0 a config with `kafkareceiver:` is rejected (`unknown type`, verified against the container's own error and `receiver/kafkareceiver` at tag v0.166.0). The component package, defaults (`otlp_spans`/`otlp_proto`) and the signal-scoped config shape (`traces.topics`, `traces.encoding`) are unchanged — the design's §3.2 table matches this version exactly. The test therefore configures type `kafka` and says so in a comment.
- Testcontainers in this repo is 2.0.5 (not 1.20.x): `Network` is a plain `AutoCloseable` interface, so the shared network is an idempotent list-then-create via DockerClient wrapped in a two-method anonymous `Network`.

## Verification

- Focused: `mvn verify -pl tc-ingester -am -Dit.test=CollectorCompatibilityE2EIT` — green (8.7 s with cached image), unique ids per run.
- `mvn spotless:apply` clean; `cd tcs-v2 && mvn verify -pl tc-ingester -am` — **BUILD SUCCESS, 282 tests, 0 failures** (tc-domain 147; tc-test-infra 12; tc-persistence 35; starter 38; tc-ingester 50 = 44 IT + 6 unit), all JaCoCo gates met. The recreated Kafka container (new network/listener) ran the whole existing suite without regressions.
- One incident during development: a stale `tcs-v2-e2e` network from a killed run surfaced that docker's `checkDuplicate` is strict (409), not idempotent — creation is now list-then-create.

## Follow-ups

- None for 7-2. No KB/README edits, no commit, no production failover/benchmark/Helm work (excluded by the user), no Phase 7-3…7-6 work in this packet. The one-time Kafka container recreation (new config hash) may leave a previous reused container orphaned on dev machines — harmless, removed by Ryuk/manual cleanup.
