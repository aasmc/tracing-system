# Brief 7-propagation — fix L-05 distributed W3C propagation

## Confirmed red gate

`IdpDownstreamIT.traceparentBelongsToEachCurrentServerTrace` and `AccountDownstreamIT.auditReceivesCurrentAccountTrace` both observe `traceparent=null` on the first real RestClient/WireMock hop. All other L-01…L-04 and timeout/error tests are green. No assertion may be weakened.

## Required work

1. Diagnose the actual missing auto-configuration/instrumentation in the current Boot 4.1/OpenTelemetry/RestClient dependency chain. Confirm from effective dependencies and runtime beans rather than assuming a common library.
2. Apply the smallest standard production correction shared by all three services. Prefer the framework's supported Observation/OpenTelemetry integration over manually copying an incoming header. Do not add an unmanaged dependency/version.
3. Prove both IdP→account→audit and account→audit emit a valid W3C `traceparent` whose trace id equals the current server span, and downstream server spans share that trace. Preserve timeout/error mapping and existing custom starter export.
4. Run both propagation ITs and full `opentelemetry-demo ./mvnw verify` green with Spotless/coverage. Add no test-only production workaround and no secret logging.
5. Write root `agent/orchestration/reports/7-propagation.md` with root cause, dependency/config change and exact tests. Return verbatim. No commit/KB/README/Phase 7-1…7-6. Live Compose must rebuild images and rerun affected evidence after this fix.
