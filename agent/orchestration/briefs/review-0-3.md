# Review corrections for committed Phases 0–3 (no Phase 4 work)

## Goal

Correct confirmed review findings without changing the intended storage/query/ingest behaviour. Preserve or strengthen tests. Do not implement Kafka listeners, REST controllers, scheduling or any other future-phase work.

## Confirmed findings and required corrections

1. **`Optional` outside return types.** `tc-domain/.../trace/Span.java` has an `Optional<SpanId>` record component; `tc-domain/.../testmodel/domain/SpanBuilder.java` has an `Optional` field. Replace with a `@Nullable SpanId parentSpanId` record component (document the null contract) and a separate `Optional<SpanId> parent()` return accessor if useful. Update all callers/assertions and `SpanBuilder` accordingly. Add the Boot-managed `org.jspecify:jspecify` dependency to tc-domain if needed. Add an ArchUnit check to `DomainArchitectureTest` that domain main code has no `Optional` fields or method parameters. Update the affected `agent/design-v2/05-domain-model.md` signatures/table with a concise deviation note; do not leave the old contract there.
2. **Raw JDBC and positional SQL remain in tests/test-infra.** Refactor `tc-test-infra/.../JdbcProbe.java` to own `NamedParameterJdbcTemplate`; no raw `JdbcTemplate`/`JdbcOperations`, no API exposing them, no `Object...` positional binds. Use named parameters and `Map`/`MapSqlParameterSource`, including `Map.of()` for parameterless statements. Remove every actual SQL `?` placeholder and every `probe.jdbc()` call across the reactor. A `dataSource()` accessor is acceptable for the few same-connection lock fixtures. Convert SQL concatenation to Java text blocks and bind JSON/key values by name rather than concatenating them.
3. **P-14 plan fixture.** `AttributeSearchRepositoryIT` manually converts named SQL through positional `?`, `PREPARE` and raw callbacks. First try PostgreSQL 18's standard `EXPLAIN (GENERIC_PLAN, ANALYZE) <repository SQL>` through `NamedParameterJdbcTemplate`, preserving assertions for the attribute index and executor-time partition pruning. This should remove the manual placeholder conversion. If the standard feature cannot express the test, stop and report rather than silently weakening the test.
4. **Dependency injection.** Remove all field/setter injection and `@Value` in TCS v2, including tests. Use constructor injection; a single constructor needs no `@Autowired`. Remove redundant `@Autowired` from existing single constructors. In `WireMockIT`, inject `Environment` and read the existing issuer property instead of using `@Value`.
5. **Logging.** `KafkaSpanExporter.BatchFailures.logIfAny` stringifies only the root cause and drops the stack trace. Pass the most specific cause as the last SLF4J argument instead. Strengthen an existing starter test if it can observe the logged throwable without introducing a new dependency.
6. **Immutability.** Defensively copy `configuredSearchableKeys` in `IngestService` (`List.copyOf` or `Set.copyOf`, matching the field type).

## Binding rules

- Read and follow `agent/orchestration/CONVENTIONS.md` and `CLAUDE.md`; their rules now explicitly cover tests and test infrastructure.
- Russian comments/Javadoc, English identifiers/log/exception messages, text blocks for multi-line strings, no raw `JdbcTemplate`, no SQL `?`, no bare `jdbc.execute`, constructor injection everywhere.
- Direct `Connection`/`Statement` may remain only where a same-connection lock/role/bootstrap fixture genuinely needs it; do not use it as a general query API.
- Do not edit the knowledge base or orchestration files; the orchestrator owns those in this packet.

## Verification

1. Run focused tests for every changed behaviour, then `mvn spotless:apply` in `tcs-v2`.
2. Run `cd tcs-v2 && mvn verify`; it must be green with all existing coverage gates.
3. Re-scan the whole reactor for `JdbcTemplate`/`JdbcOperations` outside architecture tests, SQL `?`, `@Autowired`, `@Value`, and `Optional` fields/parameters/record components. Report any legitimate external-library API usage separately.

## Report

Write `agent/orchestration/reports/review-0-3.md` using the report template and return it verbatim. List files by finding, exact verification result, any unresolved item and any behavioural contract change. Do not commit.