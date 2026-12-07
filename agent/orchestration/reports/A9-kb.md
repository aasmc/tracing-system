# A9-kb — DONE

Updated `docs/knowledge-base/index.html` from actual accepted code and live evidence. Footer: 7 December 2026, base HEAD `59413fef6b3dbb29538dce039940eafca40cd8ed`. No production code, tests or plan checkboxes were changed by the KB task.

## Content

- `tc-domain`: criteria/widget/rule/retention invariants, 20-criterion limit, non-empty important rules, whole-second retention up to 365 days and full-definition SHA-256 fingerprint.
- Schema/persistence: 003/004 settings, important storage, operation projection and versioned work requests; PK/FK/cascade/index choices, historical rule matches without settings FK, membership without trace FK, orphan resource cleanup and least-privilege grants.
- Ingester: revision double-read and immutable snapshot, canonical-index AND/OR classification, full-trace stats, same-transaction complete copy, late spans, error latch, expiry extension only for a new match, afterCommit/versioned backfill and expiry cleanup. Documented scheduler pool size 2 and separate `tcimport` advisory key.
- Query API: settings CRUD/revision/optimistic locking and validation, read-only REPEATABLE READ snapshots, ordinary/important routing without first-hour duplication, analytics CTE semantics and group limit, versioned pending CAS, live/fingerprint rebuild, ordered merge into the smallest UUID, important/partial operation reads and `dataAsOf` meanings (analytics snapshot vs operation checkpoint).
- UI: `/`, `/search`, `/important`, `/settings`, admin scope, server-provided URL windows, 15-second refresh, retained data on errors, 409 handling, accessible error/expiry/partial badges and server-authoritative importance.
- Demo: real admin JWT settings initialization, five generic widgets/two rules, idempotent rerun, analytics/API/SQL/Chromium verification and shortened important retention. Excluded production failover/benchmark/deployment is explicitly not presented as completed or planned work.
- Replaced stale on-request operation-linking, GET-only CORS, one-hour-only and no-real-Keycloak statements in touched sections.

## New autonomous inline SVG/JS animations

- `importantIngest`: revision snapshot → classification → full stats → same-transaction copy/work request.
- `importantMaintenance`: independent scheduler/lock → versioned backfill → afterCommit → expiry/orphan cleanup.
- `operationProjection`: pending versions → fingerprint rebuild → linker → merge → CAS → cleanup.
- `analyticsRead`: window/widgets → REPEATABLE READ → CTE aggregation → result without graph traversal.
- `uiAnalytics`: server options → URL window → timed query → cards → retained data on error.

All five have text step lists and use the existing IntersectionObserver/requestAnimationFrame player, automatic repeat, visibility pause and reduced-motion renderer. Existing unrelated flows were preserved.

## Verification

- JavaScript parsed by `node --check`: PASS.
- Static DOM audit: **20 HTML flows = 20 FLOWS specs**, **218 unique IDs**, **36 valid anchors**, no external scripts/styles, `git diff --check` PASS.
- Real Chromium `file://`, desktop 1440×1000:
  - 20 flows and 136 generated text steps;
  - automatic `шаг 1 / 6 → шаг 2 / 6`, full-loop return to `шаг 1 / 6`;
  - button pause/resume, offscreen pause and resume;
  - emulated `document.hidden=true` froze progress and restoring false resumed it;
  - `#query-analytics` navigation worked;
  - no horizontal overflow, page errors or console errors.
- Real Chromium mobile 390×844: automatic progress, no horizontal overflow or JS errors. Desktop/mobile screenshots were visually inspected and then removed as non-deliverables.
- Real Chromium with `prefers-reduced-motion: reduce`: all **20** flows immediately rendered `статичный кадр` with summaries; no movement after 3.2 seconds; text steps remained available.
- Final desktop/mobile smoke after DTO wording corrections: no JS errors or horizontal overflow.
- Checked DTOs during review: important stats contains only `total/errors/errorRate/from/to/dataAsOf`; analytics `dataAsOf` is the response snapshot time, operation `dataAsOf` is checkpoint `projectedAt`. Documentation was corrected accordingly.
- Markdown links in the four A9 README files rechecked after a small post-review README precision fix: **20 checked, 0 missing**.

No generated browser output remains in the repository or `/tmp/tcs-a9-kb-*`. Maven/UI/live suites were not rerun for this HTML/documentation-only change; accepted evidence remains in `A9-demo.md`, `A9-infra-review.md` and `A9-browser-review.md`.
