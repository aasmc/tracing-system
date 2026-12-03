# Report 5ab — Phase 5 steps a+b: REST API, security, OpenAPI and test model

**Status:** DONE

## What exists now

All in `tcs-v2/tc-query-api` (package `ru.aasmc.tracing.collector.query`), Russian Javadoc/`@DisplayName`, `-Werror`/Spotless clean:

- **Endpoints (03 §4.3, all 7 under `/api/v2`)**: `TraceController` (`GET /traces/{traceId}`, `GET /spans/{spanId}`, `GET /traces/{traceId}/business-operations`), `SearchController` (`GET /traces` with `attr.*` read from the raw request — dynamic keys stay out of OpenAPI — plus `from`/`to`/`limit`/`cursor`, and `GET /attribute-keys`; clamp warnings go out as RFC 7234 `Warning: 299 - "…"` headers, one per warning), `BusinessOperationController` (`GET /business-operation-definitions`, `GET /business-operations/{definition}?key=&value=`). Responses reuse the application view records unchanged (nullable fields, typed attribute JSON, cursor).
- **Span lookup** added to the application layer (03 §4.1/§4.6): `SpanMatches` view record + `TraceAssembler.spanMatches(SpanId)` (limit `max-span-matches`, `QueryTransactions` timeout).
- **Errors**: `QueryApiExceptionHandler` → RFC 9457 `ProblemDetail` with `code` property; mapping — `NO_CRITERIA`/`TOO_MANY_CRITERIA`/`INVALID_TIME_RANGE`/`INVALID_CURSOR`/`INVALID_TRACE_ID`/`INVALID_SPAN_ID`/`KEY_NOT_IN_DEFINITION` → 400, `TRACE_NOT_FOUND`/`UNKNOWN_DEFINITION` → 404, `QUERY_TIMEOUT` → 503 with the "add another criterion" hint. Path ids parse via `TraceId.parse`/`SpanId.parse`, so bad hex is 400 `INVALID_*_ID`, not 500.
- **Security**: `SecurityConfiguration` — stateless JWT resource server; `/api/**` requires `SCOPE_<tcs.security.required-scope>`; `/actuator/health/**` and `/v3/api-docs[.yaml]/**` public; `/actuator/prometheus` restricted to `tcs.security.prometheus-allowed-cidrs` (empty = deny; new property, design names none); CORS GET-only from `tcs.security.cors-allowed-origins` (design §4.12); `SecurityProperties` record. Production `issuer-uri: ${OIDC_ISSUER:}` — context fails fast on first use when unset.
- **OpenAPI**: managed `springdoc-openapi-starter-webmvc-api`; `paths-to-match: /api/v2/**`; `OpenApiConfiguration` pins info, Bearer scheme and a **relative server URL `/`** (the generated one embeds the random port and would break R-08 diffs). Canonical document generated from the live `/v3/api-docs.yaml` via a temporary dump IT (since deleted) and committed at **`src/main/resources/openapi/tc-query-api.openapi.yaml`** (all 7 paths, all view schemas).
- **Replica fallback (item 6)**: `ReplicaFirstDataSource` (replica first; health = connection validation, cached for new `tcs.query.fallback-health-cache-ttl`, `Clock`-driven) + `QueryFallbackDataSourceConfiguration` active only when `tcs.query.fallback-datasource.url` is set (binds Boot's `DataSourceProperties` for `spring.datasource` = replica and `tcs.query.fallback-datasource` = primary, UTC init-sql on both pools). Without fallback config the single auto-configured datasource stays — reads never silently run on the primary.
- **Test model (5b-1)**: reusable `IdpLoginFixture` (IdP trio through the real `SpanBatchWriter`, partitions via `TestPartitions`, roles switched internally, unique values per call) — `BusinessOperationServiceIT` refactored onto it; `QueryApiIT` gained the `webEnvironment` alias; a test-only servlet filter runs HTTP-handled reads under `tc_query` (server threads have no `TestRoles`); `QueryApiSecurityTestConfiguration` provides a **real** `JwtDecoder` (`JwtDecoders.fromIssuerLocation` against the WireMock issuer: discovery + JWKS + iss/exp validation). `RestWiringSmokeIT` (RANDOM_PORT, real JWTs) proves the wiring: every endpoint 200 with `reader()`, 401 without token, 403 without scope, health/api-docs public, 404/400 ProblemDetails. It is wiring smoke, not the R-packet; it was needed to keep the coverage gate green without R-tests.

## Verification

- `mvn spotless:apply`; `cd tcs-v2 && mvn verify -pl tc-query-api -am` → **BUILD SUCCESS**: module 42 tests green (existing 36 + smoke 3 + updated properties tests), lower layers green (tc-domain 147, tc-test-infra 12, tc-persistence 33).
- **Coverage: line 551/609 = 90.5 %, branch 135/174 = 77.6 %** — gates (85/75) met.

## Decisions & findings for the orchestrator

- **Infra finding**: `TcWireMockConfiguration`'s `DynamicPropertyRegistrar` cannot feed condition-gated auto-config — Spring Framework applies registrar beans in `finishBeanFactoryInitialization`, after `IssuerUriCondition` is evaluated — so Boot's `issuer-uri` auto-config never sees the WireMock issuer. Tests therefore declare a real decoder bean; if the property path itself should be exercised, R-06 needs a `@DynamicPropertySource` method (searched only in the test-class hierarchy) or a fixed-port issuer.
- Boot 4 specifics: `TestRestTemplate` needs `@AutoConfigureTestRestTemplate` plus test deps `spring-boot-resttestclient` **and** `spring-boot-restclient`; `DataSourceProperties` moved to `org.springframework.boot.jdbc.autoconfigure`.
- New config surface: `tcs.query.fallback-health-cache-ttl` (5s), `tcs.security.{required-scope,cors-allowed-origins,prometheus-allowed-cidrs}` — worth a 03 §4.10/§4.12 deviation note in 5d/5e.

## Remaining R-work

- R-01…R-09 as planned: detailed JSON-shape/error-code matrix (R-01…R-05, R-07), security matrix incl. CORS and prometheus CIDRs (R-06), committed-vs-runtime OpenAPI diff (R-08 — document is committed and port-free), replica failover against the new `ReplicaFirstDataSource` (R-09 — set `tcs.query.fallback-datasource.*` per class and break the replica URL). Known coverage gaps until then: exception-handler timeout path, fallback datasource, security CIDR manager.
