# Brief 6-contract — correct OpenAPI nullability found by Phase 6

## Goal

The UI found that the canonical/runtime OpenAPI schemas do not express JSON nullability already present in real R responses. Correct this backend contract within the Phase 6 integration boundary; runtime JSON behaviour does not change.

## Required work

1. Inspect actual query view records and R-test responses: at minimum nullable `nextCursor`, operation `start`/`end`, root fields when rootSpanFound=false, parent span id, resource/scope fields and any other explicitly nullable view component. Do not guess: use the Java declarations and existing IT JSON.
2. Make both generated runtime schemas and the canonical YAML express those nulls using the correct OpenAPI version idiom. Prefer a general annotations-aware/customizer solution over hiding the issue in UI fixtures. Preserve required/non-nullable fields and all existing semantic extensions/error responses.
3. Extend `OpenApiIT` with explicit nullable/non-nullable assertions for every affected schema field; retain byte parity. Regenerate canonical YAML from runtime, never hand-edit it.
4. Run focused query-api tests, spotless and full `tcs-v2 mvn verify` with coverage gates. Record exact totals.
5. Write `agent/orchestration/reports/6-contract.md`; no commit, no KB update, no Phase 7. The UI implementer will regenerate its client and remove fixture-only nullability casts afterwards.
