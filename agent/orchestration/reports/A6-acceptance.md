# A6 acceptance — ACCEPT

Base: `a3f7932`. Acceptor: agent-47 (`work-acceptance-reviewer`).

**ACCEPT.** All stage-6 requirements are implemented in actual code and covered by real PostgreSQL/HTTP/timeout/OpenAPI tests.

- Analytics windows use the shared Clock, accept 1m/exact max and reject malformed/non-positive/max+1s with stable 400 codes; no silent clamp.
- Scalar/group trace and operation queries implement AND criteria, distinct entity counts, error semantics, definition filtering and multi-value group deduplication. SQL reads at most 21 groups; API returns at most 20 with `groupsTruncated`.
- Operation counts use only the A5 projection; no `OperationLinker` is called by analytics or important-operation request services. A three-trace operation counts once.
- Attribute suggestions expose only indexed keys/values with literal prefix and bounded limits.
- Important operations check live registry expiry directly, return historical/available error information and partial state, and use stable `(started_at,id)` keyset pagination. Deterministic sign-bit UUID fixtures and canonical text ordering eliminate the Java/PostgreSQL test flakiness found in review.
- Real lock tests produce 503 query timeouts; named JDBC, UTC, immutable DTOs, Russian Javadoc/DisplayName and canonical 17-path OpenAPI parity passed.
- Final verify: **BUILD SUCCESS**, domain 173, test-infra 12 IT, persistence 2 architecture + 58 PostgreSQL IT, query-api 118 IT; zero failures/errors/skips, all coverage gates green.

Final independent review: `agent/orchestration/reports/A6-review.md`, **APPROVE**. No blocker remains.
