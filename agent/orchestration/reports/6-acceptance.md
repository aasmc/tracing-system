# Phase 6 acceptance gate (acceptor, 2026-12-03)

**Verdict: ACCEPT.**

Scope: plan §8 of `agent/design-v2/09-implementation-plan.md`, design 03 §6, brief `briefs/6e.md`, reports `6ab.md`, `6-contract.md`, `6c.md`, `6d.md`, `6-review.md`, `6-rereview.md`, `6-review-fix.md`, `6-final-review.md`. Every item verified against the actual UI/backend code and **independently re-run gates** (UI typecheck/unit/E2E/generation/build/gzip/Lighthouse/Docker smoke and the full backend `mvn verify`), not taken from the reports.

## 1. 6a/6b — standalone app, routes, client, auth, MSW, delivery: CONFIRMED

- `tcs-v2/tc-ui` is a standalone npm project — it is **not** in the Maven reactor (`tcs-v2/pom.xml` modules list has no tc-ui) and no backend file couples to it. Direct dependencies are exact-pinned (React 19.1.1, TS 5.9.2, Vite 7.1.3, React Router 7.8.2, TanStack Query 5.85.5, oidc-client-ts 3.3.0, openapi-typescript 7.9.1, openapi-fetch 0.14.0) with a committed lockfile.
- Routes per 03 §6: `/` (search), `/traces/:traceId` (`?span=`), `/operations/:definition` (`?key=&value=`), plus an accessible not-found page (`App.tsx`).
- Runtime config: `/config.json` loaded/validated at start (`src/config/runtime.tsx`); no build-time production values; `public/config.json` holds local-dev settings only.
- `AuthProvider`: OIDC Authorization Code + PKCE (`response_type: 'code'`), session storage, callback/silent-renew endpoints, automatic renewal, return-to-path handling, and the review-mandated retained-user renewal-failure recovery screen ("Требуется повторная аутентификация", `removeUser()` + redirect with `returnTo`) — verified in code.
- Generated API client: `src/api/generated/tc-query-api.ts` is generated only from the committed canonical YAML (`generate-api` script) and gitignored; `serializeSearchQuery` appends repeated `attr.<key>=<value>` pairs through openapi-fetch's `querySerializer` — dynamic keys are not misrepresented as OpenAPI parameters; `ApiError`/ProblemDetail and `Warning` header handling present.
- MSW model: handlers for all seven endpoints with AND semantics over repeated criteria, duplicate elimination, descending trace-id cursor paging via **opaque base64url cursors** (`cursor.ts`, 43-char, malformed/raw cursors rejected), retention/limit warnings, 400/403/404/503 ProblemDetails with `title` === `code` for every fixture.
- Delivery: multi-stage `Dockerfile` (node build incl. `npm ci` + API generation → nginx 1.27), `nginx.conf` with `try_files … /index.html` SPA fallback and `Cache-Control: no-store` on `/config.json`, `docker/40-runtime-config.sh` injecting `API_BASE_URL`/`OIDC_ISSUER`/`OIDC_CLIENT_ID` via `jq`.

## 2. U-01…U-06 and review corrections: CONFIRMED

Independently re-run: **7 files / 37 Vitest tests, all green** (u01 9, u02 5, u03 7, u04 2, u05 3, u06 9, review-contract 2) and **6/6 real Chromium tests** (Playwright 1.55.0).

| Id | Verdict | Evidence (assertion names/content read) |
|---|---|---|
| U-01 | ✅ | 32/16-hex routing incl. uppercase normalization, one-match navigation with `?span=`, zero/one/many span matches, and rejection of empty/short/non-hex input with explicit proof **no lookup request was sent** (`lookupRequests` empty) |
| U-02 | ✅ | add/remove criteria rows, key autocomplete, repeated identical key/value pairs sent as separate parameters, UTC range serialization, results table, clamp `Warning`, keyset "Load more" to the final (opaque, decodable) cursor, delayed loading, empty result, error preserving form values |
| U-03 | ✅ | parent-derived depth (child before parent), partial/rootless + truncation banners, real virtualization below the 41-row count, collapse/expand, deep-link highlight + drawer from `?span=`, late deep-link scroll-into-window, full roving keyboard commands (Up/Down/Home/End/Left/Right/Enter/Space), and the residual manual-scroll → external focus → Tab re-entry with exactly one rendered `tabIndex=0` row |
| U-04 | ✅ | typed attributes incl. `empty:null`, int-as-string, base64 bytes, kvlist and array; events, links/traceState, resource/schema, scope; accessible close, cancel handling, URL cleanup, focus restoration; native Escape/focus exercised in Chromium |
| U-05 | ✅ | operation chip + navigation, three-trace shared timeline, linking-value tags through to a selected span, error bar/banner, truncation banner, empty operation with null bounds and no axis bars |
| U-06 | ✅ | PKCE redirect with return-to-path, callback restoration, silent-renew success/failure, **retained-user renewal failure → visible recovery → stale-token cleanup → re-login with returnTo**, logout, dedicated 403 with account-switch action, actionable 503 `QUERY_TIMEOUT`, and unique IDs for simultaneous errors. Explicitly not claimed as an external-IdP E2E (UserManager adapter fake + OIDC storage fixture only) |

Review corrections verified in production code: (1) `AuthProvider` recovery screen (above); (2) `Waterfall` clamps the roving tab stop into the rendered window (`tabStopIndex = min(max(remembered, first), last-1)`) so a visible fallback row always has `tabIndex=0`, plus scroll-into-view deep links and complete keyboard commands; (3) placeholder uses `--muted: #486581` (`input::placeholder { color: var(--muted) }`), Chromium-measured 6.08:1 in the Playwright contrast test; (4) `scripts/lighthouse.mjs` asserts screen readiness (URL + populated search rows / open drawer dialog / three operation bars) before **and** after each `snapshot()` audit and rejects a mismatched `finalDisplayedUrl`; (5) MSW opaque cursors + `title === code` (review-contract test enforces both); (6) `ErrorNotice` uses `useId` for unique title IDs, no `.first()` ambiguity in E2E.

## 3. OpenAPI nullability correction: CONFIRMED

`OpenApiNullabilityConfiguration` reflects over top-level view records' jspecify `@Nullable` components (read via `RecordComponent.getAnnotatedType()`) and adds `"null"` to the property type set (OpenAPI 3.1 idiom), migrating the legacy single `type` field first; free-form schemas and `$ref`s untouched. The canonical YAML contains **exactly 8** `type: […, "null"]` unions (`nextCursor`, `start`/`end`, `parentSpanId`, `statusMessage`, `traceState`, `version`, `schemaUrl`); `TraceSummaryView.rootSpanName`/`rootServiceName` remain non-nullable (verified in the YAML and asserted by `OpenApiIT.given_…nullabilityMatchesViewRecords`: 8 nullable + 8 non-nullable + the free-form `AttributeView.value` guard). Byte parity and prior semantic assertions retained — `OpenApiIT` 4/4 green in the independent backend run. UI side: **zero `as unknown as` casts remain** in `tc-ui/src` — the generated types no longer need fixture double casts.

## 4. Final gates — independently re-run: CONFIRMED

- `npm run typecheck` green (strict `tsc --noEmit`); `npm test` 37/37; `npm run test:e2e` 6/6 Chromium; `npm run generate-api` deterministic from the canonical YAML; `npm run build` green (108 modules).
- **Bundle budget:** emitted runtime assets `index-ZZYVvuuQ.js` (gzip 110,228 B) + `index-BVJWtY4l.css` (gzip 4,345 B) = **114,573 B gzip < 300 KB** — measured independently, exact match with the orchestrator's number.
- **Lighthouse accessibility** (pinned 12.8.2, snapshot mode with readiness assertions): search **100**, trace+open-drawer **100**, operation **100** — each ≥ 90 with ready-state and final-URL checks passing.
- **Docker/nginx smoke** (re-executed by this gate): image built from the `tcs-v2` context; ephemeral container returned 200 for `/`, a deep trace route (byte-identical SPA HTML), an emitted asset, and `/config.json` with exact injected values and `Cache-Control: no-store`; container and image removed and their absence verified.
- Artifact hygiene: `node_modules`, `dist`, `.lighthouse`, `test-results`, `public/mockServiceWorker.js`, `src/api/generated` all gitignored; `git ls-files --others --exclude-standard` lists only real sources — no hidden generated/test artifacts.

## 5. Independent review: CONFIRMED

`6-review.md` (6 findings) → `6-rereview.md` (1 residual) → `6-final-review.md` **APPROVE**. Every finding and the residual were verified fixed in the actual code/tests as itemized in section 2. Conventions hold: Russian accessible copy throughout, focus/keyboard support (roving tab stop, native dialog), no false external-IdP claims anywhere.

## 6. Backend gate and Phase-7 boundary: CONFIRMED

Independent `cd tcs-v2 && mvn verify`: **BUILD SUCCESS in 1:48, 365 tests, 0 failures/errors/skipped** (tc-domain 147; tc-test-infra 12; tc-persistence 2+33; starter 38; migrator 7; tc-ingester 6+43; tc-query-api **77**), `jacoco:check` met for all three gated modules (tc-query-api line 96.3 % / branch 78.1 %), `spotless:check` clean in all 9 modules — matching the orchestrator's evidence exactly. **No Phase 7 implementation**: no `IdpLoginE2EIT`/`CollectorCompatibilityE2EIT`, no Helm chart/deployment manifests anywhere (grep; only plan-document mentions).

## 7. Post-acceptance obligations

Correctly pending per the brief: plan §8 checkboxes (6a-1, 6b-1, 6c-1/U-01…U-06, 6d-1, 6e-1) are unticked, §10.9 is absent, STATE not yet marked accepted. After this ACCEPT the orchestrator is to tick plan §8, add the §10.9 results entry, update STATE/CLAUDE, refresh the knowledge base with a real tc-ui section, and commit code/docs and the page separately after a final verify.

## Blockers

None.
