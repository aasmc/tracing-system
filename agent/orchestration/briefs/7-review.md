# Brief 7-review — independent full demo review

Read-only cold review of Phase 7-0 after the live packet. Review both the root repository and nested `opentelemetry-demo`; do not edit or rebuild while the orchestrator verifies.

Check actual code and live evidence against plan 7-0/L-01…L-12:

- exactly three business modules, real starter/Kafka export, W3C propagation and typed annotation/searchability/correlation without secret leakage;
- bounded state/threading/transactions, timeout/error mapping and business workflow correctness;
- Compose health/dependency/order, clean-image builds, internal JWKS + public issuer/audience, role-gated Keycloak demo/noaccess, CORS and ports/networks/resource limits;
- load generator workflow semantics, bounded retries/concurrency/shutdown and failure accounting;
- verifier/browser tests prove actual content, not just health/score/status; cleanup traps and no false positive from stale containers/data;
- DLQ headers/continuation/metrics, outage/lag/offset/recovery/idempotence, finite-load assertions and three-run evidence on the final SHAs;
- README commands are real and complete; no claim of external benchmarks/unrun checks;
- Russian comments/DisplayName, constructor injection, named JDBC, text blocks and artifact hygiene.

Return APPROVE or CHANGES REQUIRED with severity, exact paths/lines and live-evidence gaps. The orchestrator saves the verdict and dispatches corrections. No self-acceptance, commit, README/KB or existing 7-1…7-6 implementation.
