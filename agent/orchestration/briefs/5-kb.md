# Brief 5-kb — refresh knowledge base after Phase 5 acceptance

Update only `docs/knowledge-base/index.html` per the project knowledge-base skill. Preserve working Phase 4 and earlier sections/contracts.

## Content

- Overview and tc-query-api: REST is now real, remove its «запланировано» badges. Show automatic animated HTTP flows for trace/span/search/attribute-keys/business-operation endpoints through controllers → application services → transactions/repositories → PostgreSQL.
- Document exact endpoint map, trace-id-only cursor, repeated `attr.*` values as AND-ed criteria with duplicate dedup, RFC 7234 Warning, typed attributes/int-as-string and RFC 9457 ProblemDetail codes/statuses including real query timeout.
- Security flow: real OIDC issuer discovery/JWKS/JWT validation, `SCOPE_tcs.read`, 401/403, public health/OpenAPI, GET-only CORS with exposed Warning, Prometheus CIDR restriction.
- OpenAPI: managed springdoc, `x-attr-criteria` extension for dynamic criteria, shared ProblemDetail schema, actual error responses/Warning header, canonical resource `tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml` and byte+semantic parity tests.
- Replica fallback: replica-first validation, cached health via Clock, primary fallback and pool lifecycle; do not claim reads always use primary.
- Test infrastructure: real JWTs with/without scope, early DynamicPropertySource for Boot auto-config, server-side tc_query role filter, IdP fixture through real writer.

## Delivery

Keep one self-contained Russian HTML, modern responsive design, autonomous visible-only looping flows, hidden/offscreen pauses and reduced-motion static state. REST must no longer be marked planned; UI remains future. Footer date 3 December 2026 and placeholder `PHASE5_COMMIT` for the orchestrator to replace with the Phase 5 code commit hash.

Verify real Chromium desktop/mobile: all anchors including new subsections, autoplay/full loop, offscreen/hidden pause, reduced motion, zero JS errors and no horizontal overflow. Do not edit other files, commit or start Phase 6.
