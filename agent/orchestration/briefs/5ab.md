# Brief 5ab — Phase 5 steps a+b: REST API, security, OpenAPI and test model

## Goal

Create the REST adapter API/wiring and its test model according to plan 5a-1/5b-1. No R-01…R-09 test packet and no production step-d behaviour beyond what is needed for coherent endpoint/security/API wiring.

## Scope

1. **Dependencies:** use the already managed `springdoc-openapi-starter-webmvc-api` (`${springdoc.version}`) and Boot-managed security/OAuth2 resource-server starters. Do not invent versions or add an unmanaged library.
2. **Endpoints/DTOs:** controller mappings under `/api/v2` exactly as design 03 §4.3, reusing the existing application services and DTO/view records where possible. Cover trace/span/search/attribute-keys/business-operation definitions/operation-by-value/operations-of-trace. Preserve cursor, warnings, nullable fields and typed attribute JSON.
3. **Errors:** RFC 9457 `ProblemDetail` with the design's `code` property and stable HTTP mapping for every 03 §4.11 code, including query timeout. Invalid path ids must become `INVALID_TRACE_ID`/`INVALID_SPAN_ID`, not a generic 500.
4. **Security:** JWT resource server using the existing issuer/WireMock infrastructure; every `/api/**` requires `SCOPE_tcs.read`; health is public; configurable CORS origins; do not weaken authentication for tests. Keep actuator/prometheus restrictions as design states.
5. **OpenAPI:** springdoc `/v3/api-docs` plus a committed canonical OpenAPI document for `/api/v2`, in a clear module resource path. R-08 will later prove runtime/document parity, so keep generation/determinism in mind.
6. **Replica fallback API:** inspect current datasource wiring and introduce only the routing/health abstraction needed for R-09; do not silently run all reads on the primary.
7. **Test model:** reuse/extend existing `TestJwtIssuer` for tokens with and without `tcs.read` (do not duplicate issuer logic). Add a reusable seeded IdP fixture through the real Phase-2 writer, with partitions/roles handled explicitly. Existing full-context tests must still boot.

## Contracts and rules

- Read design 03 §4.3–§4.13, 06 UC-05…UC-10 and the existing query services/DTOs before editing.
- Russian comments/Javadoc/DisplayName; constructor injection; text blocks; Optional return-only; named JDBC only; no new plain `*Test` outside accepted exceptions.
- Do not add R-tests, weaken application-service contracts, or start UI/Phase 6.
- Keep unrelated Phase 4 code unchanged.

## Verification/report

- `mvn spotless:apply`; `cd tcs-v2 && mvn verify -pl tc-query-api -am` — existing reactor contexts/tests green under `-Werror` and coverage gates.
- Write `agent/orchestration/reports/5ab.md` per template: files, OpenAPI resource location, security/datasource decisions, exact verification and remaining R-work. Return verbatim. Do not commit or update the knowledge base.
