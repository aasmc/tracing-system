# Java/Spring Conventions — binding for every worker

Violations of this file are review findings. It complements `CLAUDE.md` (KISS/DRY/YAGNI, Javadoc rules).

## Optional and null

- `Optional` is a **return type only**. Never a method parameter, never a field, never a collection element, never inside a record component. This applies to production code, tests and test models.
- "Optional parameter" = method overloads, or a parameter object with a documented absent state. `null` parameters only with a `@Nullable` annotation and a Javadoc contract stating what `null` means.
- No `Optional.get()` without a guard; use `orElseThrow` with a meaningful exception.

## API design

- Public API types are immutable: records with compact-constructor validation; collections defensively copied (`List.copyOf`).
- No boolean flag parameters that switch behaviour — overloads or a parameter object.
- Narrow signatures: a method takes what it needs, not a grab-bag context object.
- Exceptions: unchecked only; typed exceptions at module boundaries; never swallow, never `catch (Exception)` without rethrow or documented handling.

## Spring

- Constructor injection only, in production code and tests (single constructor: no `@Autowired` annotation needed). No field/setter injection and no `@Value`; tests read dynamic properties through `Environment` or a properties object.
- Configuration via `@ConfigurationProperties` (records where possible), never `@Value` scattered in code.
- Beans defined in configuration classes, not by component-scanning framework wiring into domain code.

## Persistence

- SQL lives only in the persistence adapters and the changelog/partition functions.
- **`NamedParameterJdbcTemplate` only** in production code, tests, test models and `tc-test-infra`. Raw `JdbcTemplate` / `JdbcOperations` is forbidden, including a probe API that exposes them.
- **Named parameters only** (`:name`) — no `?` placeholders in SQL, and no bare `jdbc.execute(...)`: every application/probe statement goes through the named-parameter template with a parameter source (an empty `Map.of()` when it has no parameters).
- Direct `java.sql.Connection`/`Statement` is reserved for infrastructure that cannot be expressed by the named template: multi-statement Liquibase bootstrap, `SET ROLE` while a connection is being issued, and same-connection transaction/lock fixtures. It must not become a general query API.
- **`queryForObject` returns nullable** — never rely on implicit unboxing of its result. Handle the null case explicitly: `Objects.requireNonNull(…, "message")` when the query must return a row, or `Optional.ofNullable`.
- All timestamps UTC end to end; no reliance on JVM default time zone.
- Batch writes are idempotent; every constraint violation a caller can hit is mapped to a typed exception, documented in Javadoc.

## Code style

- Multi-line strings (SQL, messages) are Java text blocks (`"""`), never `+` concatenation.
- `@DisplayName` is written in **Russian**, plain language, no test ids (T11 unchanged otherwise).
- Every non-obvious decision is documented where a reader will trip over it: schema decisions in the changelog, query mechanics in the adapter Javadoc.

## Language

- All code comments and Javadoc are written in **Russian**. Identifiers, log messages and exception messages stay in English. Design/orchestration documents stay in English.

## Schema decisions

- Every non-obvious schema decision is documented with a comment in the changelog next to the DDL it concerns — e.g. why a table has no primary key, why a column is nullable, why an index includes specific columns. A reader of the changelog alone must understand the decision without the design docs.

## Mechanically enforced

ArchUnit rules back the checkable subset (e.g. no `Optional` in parameters/fields of public API). If you add a rule to this file that ArchUnit can express, add the rule to the module's architecture test.
