# Report 3b-ing — ingester test model (plan 3b-1, 3b-2)

**Status:** DONE

## What exists now

Test-jar of `tcs-v2/tc-ingester`, package `ru.aasmc.tracing.collector.testmodel.ingest` (Russian Javadoc):

- `OtlpRecords` (3b-1) — `encode(timestamp, registeredSearchableKeys, spans)` runs the starter's real public `KafkaSpanExporter` over a `MockProducer`-backed `KafkaTemplate` (no broker) and returns the resulting `ConsumerRecord<String, byte[]>`: key = trace id hex, value = OTLP/protobuf, `tcs-searchable-attribute` headers, CREATE_TIME timestamp.
- `IdpOtlpRecords` — the three golden IdP records (T1 password / T2 second factor / T3 token) built deterministically from `IdpScenario` (ids, span starts, correlation attributes; services `idp-auth-service`/`book-store-service`); each `Golden` carries name, expected key and expected searchable headers computed from the scenario, independent of the record.
- `GoldenFiles` — golden-file comparison with regeneration: `-Dtcs.golden.regenerate=true` rewrites `src/test/resources/golden/<name>.bin`; otherwise a byte diff fails with regeneration instructions.
- `InvalidRecords` (3b-2) — `Invalid(name, record, expectedReason)` for: garbage bytes and v1 JSON (UNDECODABLE), 15-byte trace id and zero span id (INVALID_ID, built with the real protobuf builder so only the invariant is broken), `end < start` (INVALID_TIME); `all()` for parameterised tests.
- `IdpGoldenRecordsTest` — plain JUnit `*Test` under surefire (fits the surefire rules like the persistence ArchUnit test; no broker, no context): byte-for-byte golden diff of freshly encoded records + wire-contract assertions (topic, key, headers).
- Golden files generated and committed: `tc-ingester/src/test/resources/golden/idp-t{1,2,3}-*.bin` (229/300/287 bytes).
- `tc-ingester/pom.xml`: test deps on the starter (`${project.version}`), tc-domain test-jar, `opentelemetry-sdk-testing`, `opentelemetry-proto`.

## Verification

- Command: `cd tcs-v2 && mvn verify -pl tc-ingester -am` — BUILD SUCCESS: `IdpGoldenRecordsTest` 2/2 green in comparison mode (files were produced by a prior `-Dtcs.golden.regenerate=true` run), all lower modules green, `-Werror`/Spotless clean.

## Deviations from the brief / design

- `OtlpTraceRequestEncoder` is package-private in the starter, and its test helpers (`RecordingKafkaTemplate`, `SpanDataFixtures`) are package-private test classes — none are on a published API. Per the brief I did not work around that; instead the fixture drives the **public** `KafkaSpanExporter` + `SearchableAttributeKeys` (which run the real encoder inside) over a mock producer, exactly like the starter's own tests do. No starter change was needed; the wire bytes are the encoder's.

## Follow-ups for the orchestrator

- If Phase 7 wants the encoder itself public (e.g. for a shared contract module), that is a starter API decision; the current fixture needs nothing more.
- The golden test guards value bytes; key/headers are asserted in memory. If the starter's header *name* ever changes, the wire-contract test fails before the goldens do.
- `InvalidRecords` fixes one trace/span id pair and one timestamp for all invalid records — enough for A-01; add variants in step c if a test needs distinct ids.
- Suggested next packet: 3c-ing — red tests A-01…A-07 against this model (decoder/batch builder/cache/service stubs from 3a-ing are the targets).
