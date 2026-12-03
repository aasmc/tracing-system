# Independent Phase 6 UI review (agent-20, 2026-12-03)

**Verdict:** CHANGES REQUIRED.

1. **HIGH — silent-renew failure is invisible/unrecoverable while user remains present.** AuthProvider only stores the error and renders the app; after token expiry API calls become generic 401. The test unrealistically emits renewal error and user-unloaded together. Cover renewal failure with retained user and later expiry; provide visible reauthentication/recovery.
2. **MEDIUM — virtualized waterfall breaks late deep links and keyboard navigation.** Scroll reset/slicing can omit the selected row; no arrow-key/roving-focus implementation reaches unrendered rows. Add late-row deep-link and keyboard-complete navigation tests.
3. **MEDIUM — placeholder contrast remains 2.91:1.** `#829ab1` on white fails normal-text 4.5:1; use the already verified darker palette.
4. **MEDIUM — Lighthouse runner proves only a score, not rendered state.** Assert final route and deterministic search/trace-open-drawer/operation content before accepting each score.
5. **MEDIUM — MSW diverges from R contract.** nextCursor must be opaque base64url of 32 hex, not raw id; ProblemDetail title must equal the error code. Correct handlers/fixtures/tests.
6. **LOW — duplicate ErrorNotice IDs.** Simultaneous trace/operation errors reuse fixed forbidden/timeout IDs; use unique IDs/direct naming and remove E2E `.first()` ambiguity.

Confirmed sound: all eight OpenAPI nullable fields, required routes/hex handling/repeated criteria, production cursor pass-through, parent depth, native dialog behavior, operation timeline, runtime config/nginx delivery. No Phase 7 work. Review was read-only; reviewer did not rerun builds.
