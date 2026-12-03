# Report 6-contract — correct OpenAPI nullability found by Phase 6

**Status:** DONE

## What exists now

- **Nullable fields (from the Java declarations, not guessed):** `TraceSearchPage.nextCursor`, `BusinessOperationView.start`/`end`, `SpanView.parentSpanId`/`statusMessage`, `LinkView.traceState`, `ScopeView.version`, `ResourceView.schemaUrl` — all `@Nullable` record components. `AttributeView.value` (`@Nullable Object`) serializes as a **free-form schema** (`value: {}`), which already permits null in OpenAPI 3.1 — deliberately left unspecialized and asserted so. Root fields (`rootSpanName`/`rootServiceName`) are **non-null** even when `rootSpanFound=false` (the earliest span stands in), so they stay non-nullable — the "do not guess" case.
- **`OpenApiNullabilityConfiguration`** (new): an `OpenApiCustomizer` that, for every component schema whose name resolves to a top-level record of the module package, reflects over the record components' `@Nullable` (jspecify annotations are read via `RecordComponent.getAnnotatedType()` — Jackson/springdoc do not surface type-use annotations) and adds `"null"` to the property's type set — the OpenAPI 3.1 idiom (`type: [string, "null"]`). The resolver writes simple types into the legacy single `type` field, so the customizer first migrates it into the `types` set; free-form schemas (no declared type) are not narrowed, `$ref` properties are untouched. No field table exists — new top-level views are picked up automatically; the limitation (nested records would need their own resolution; none has nullable components today) is documented in the Javadoc.
  - Implementation note: a `ModelConverter`-based attempt was abandoned — springdoc 3.0.3's converter chain never invoked the custom bean for component schemas (verified empirically: zero invocations, document unchanged); the `OpenApiCustomizer` hook provably runs (it already carries `x-attr-criteria`).
- **Canonical YAML regenerated from the runtime document** (temporary dump IT, deleted afterwards) — the diff is exactly the 8 fields switching from `type: string` to `type: [string, "null"]` (6 strings + 2 date-times); nothing was hand-edited. All existing extensions (`x-attr-criteria`, `ProblemDetail`, error responses, `Warning` header) preserved.
- **`OpenApiIT`** gained `given_apiDocs_when_inspected_then_nullabilityMatchesViewRecords`: explicit nullable assertions for all 8 affected fields (type is an array, contains `"null"`, keeps the original type), non-nullable assertions for 8 required fields (incl. `rootSpanName`/`rootServiceName` and `BusinessOperationDefinitionView.description`), and the free-form `AttributeView.value` guard. Byte parity and the earlier semantic assertions retained.

## Red reason recorded

- After adding the semantic test but before regenerating: `OpenApiIT.given_apiDocs_when_apiDocsFetched_then_matchesCommittedDocument` failed — the runtime document now expressed `[string, "null"]` while the committed canonical still said `type: string`. (An intermediate run also proved the semantic test catches a non-working customizer: `TraceSearchPage.nextCursor: набор типов` was not an array.)

## Verification

- Focused: `OpenApiIT` 4/4 green after regeneration; module `mvn verify -pl tc-query-api -am` → BUILD SUCCESS, **77/77** tests, coverage gates met.
- `mvn spotless:apply`; **full `cd tcs-v2 && mvn verify` → BUILD SUCCESS**, all modules and JaCoCo gates green; tc-query-api 77/77.
- **tc-query-api coverage: line 674/700 = 96.3 %, branch 168/215 = 78.1 %.**
- Runtime JSON behaviour unchanged — only the documented contract was corrected.

## Follow-ups for the orchestrator

- The UI implementer can regenerate its client from `tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml` and drop the fixture-only nullability casts: the 8 fields above are now `["…", "null"]` unions, `AttributeView.value` stays free-form (any JSON incl. null).
- If a future *nested* view record gains a `@Nullable` component, extend `recordClassOf` to resolve nested classes (noted in the Javadoc); today's nested records have none.
