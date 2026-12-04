# Report 7-propagation — L-05 distributed W3C propagation fix

**Status:** DONE — both former red propagation tests and the complete demo reactor are green. The two tests were not edited or weakened.

## Diagnosis

- The effective `idp-service` dependency tree already contained Boot 4.1.3's `spring-boot-micrometer-tracing-opentelemetry`, `spring-boot-micrometer-observation`, `spring-boot-restclient`, `micrometer-tracing-bridge-otel` and the OpenTelemetry API/SDK. Adding another tracing or HTTP library was therefore unnecessary.
- Boot source and the runtime condition report confirmed that `RestClientAutoConfiguration` created the prototype `RestClient.Builder`; `RestClientObservationAutoConfiguration` matched live `RestClient.Builder` and `ObservationRegistry` beans and applied `ObservationRestClientCustomizer`. `MicrometerTracingAutoConfiguration` also created its propagating sender handler. Thus RestClient observation was active; the failure was not an uninstrumented `RestClient` or a missing request interceptor.
- The actual gap was the propagator selected by Boot. `spring-boot-starter-opentelemetry-test` installs a test context customizer that sets `management.tracing.export.enabled=false`. Boot 4.1.3's `OpenTelemetryPropagationConfigurations` gates its real `TextMapPropagator` with `@ConditionalOnEnabledTracingExport`; with export disabled, the condition report showed `NoPropagation#noopTextMapPropagator` matched and `textMapPropagatorWithBaggage` did not. `OtelPropagator` and the RestClient sender existed, but injected nothing through the no-op propagator, producing the observed `traceparent=null`.
- An external `-Dmanagement.tracing.export.enabled=true` diagnostic run remained red because the test customizer takes precedence. This confirmed the condition rather than masking it with a test-property workaround. Production propagation should not depend on that export/test switch, especially with the custom Kafka exporter.

## Production correction

Added the same small, framework-managed bean to exactly three application classes:

- `idp-service/src/main/java/ru/aasmc/opentelemetrydemo/idp/IdpServiceApplication.java:14`
- `account-service/src/main/java/ru/aasmc/opentelemetrydemo/account/AccountServiceApplication.java:14`
- `audit-service/src/main/java/ru/aasmc/opentelemetrydemo/audit/AuditServiceApplication.java:12`

Each bean returns `W3CTraceContextPropagator.getInstance()` as `TextMapPropagator`. Boot's no-op fallback backs off when this bean exists; the existing `ContextPropagators`, Micrometer `OtelPropagator`, Observation sender and instrumented RestClient then perform normal context injection/extraction. Audit receives the same explicit propagator for downstream server-side extraction, so the three services share one W3C contract.

No dependency or version was added: `W3CTraceContextPropagator` is already exposed by the Boot-managed OpenTelemetry API in the existing starter chain. No request/header copying code, test-only production workaround, secret logging or custom exporter change was introduced. Existing request factories, timeout/error mapping and Kafka export wiring are unchanged.

## Verification

- Focused clean command: `./mvnw clean verify -pl account-service -am -Dit.test=IdpDownstreamIT,AccountDownstreamIT -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false` → **BUILD SUCCESS**.
  - `IdpDownstreamIT`: **3/3 passed**. The unchanged propagation assertion now receives syntactically valid W3C headers on IdP→account and IdP→audit, with trace IDs equal to the respective current IdP server spans. Delay → 504 and error/unavailable → 502 remain green.
  - `AccountDownstreamIT`: **3/3 passed**. The unchanged account→audit assertion now receives a valid W3C header whose trace ID equals the current account server span. Delay → 504 and error → 502 remain green.
  - This focused run compiled the changed production classes with `-Werror`, ran Spotless and generated JaCoCo reports for IdP/account.
- Full `opentelemetry-demo ./mvnw verify` → **BUILD SUCCESS** for parent, IdP, account and audit:
  - Existing Surefire tests: **3/3 passed**.
  - IdP integration tests: **9/9 passed** — L-01 5, L-04 1, L-05 3.
  - Account integration tests: **8/8 passed** — L-02 4, L-04 1, L-05 3.
  - Audit integration tests: **5/5 passed** — L-03 4, L-04 1.
  - **Total: 25/25 tests passed, 0 failures/errors/skips.** All three executable jars were repackaged; Spotless checked all 44 Java files; JaCoCo analyzed IdP/account/audit bundles with 30/18/6 classes.
- No live Kafka broker claim is added. Existing MockProducer-based L-04 checks and all L-01…L-03 behavior remain green alongside L-05.

## Compose handoff

The live Compose agent is running concurrently and its files were not edited. **All three business images—IdP, account and audit—must be rebuilt** because their application classes changed. The live agent must recreate those containers and rerun affected distributed/live evidence; the Maven/WireMock green result does not replace that live rerun.

No commit, KB, README or Phase 7-1…7-6 work was performed. Concurrent deployment/UI files from other agents were left untouched.
