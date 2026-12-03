# Brief 6-review-fix — Phase 6 UI review corrections

Fix every finding in `reports/6-review.md` with regression coverage; do not weaken existing assertions or gates.

1. **Silent renew recovery:** test renewal failure while user remains present (no simultaneous unload), subsequent token expiry and visible recovery. Provide an accessible reauthentication action that clears/replaces the stale session as needed and preserves return-to-path; no generic hidden 401 loop. Keep successful renewal/logout tests.
2. **Virtualized waterfall:** a late deep-linked row must be scrolled/rendered/highlighted and keep its drawer/deep-link behaviour. Implement keyboard-complete tree navigation with roving focus and scrolling to newly focused rows (Up/Down, Home/End and appropriate expand/collapse arrows); add unit and Chromium coverage. Retain actual virtualization.
3. **Placeholder contrast:** replace the failing placeholder colour with a measured compliant palette value; rerun Lighthouse without relying only on its placeholder coverage.
4. **Lighthouse readiness:** before accepting each score, assert final URL and deterministic screen-specific content: populated search results, expected trace/waterfall with an actually open dialog, and expected operation timeline/bars. Fail the gate on wrong/auth/error/empty screens. Keep pinned runner and accessibility ≥90.
5. **MSW fidelity:** encode/decode cursors as base64url without padding of the 32-hex trace id; never expose raw ids as nextCursor. ProblemDetail title equals code. Update fixtures/handlers/tests and retain production cursor pass-through.
6. **ErrorNotice identity:** use unique accessible IDs (for example React useId) or direct names for simultaneous errors; add a duplicate-ID/accessible-name regression and remove ambiguous E2E `.first()` assertions.

## Verification

Record red reasons for the new tests against old behaviour. Then run typecheck, all Vitest, all Playwright, Lighthouse readiness/scores, generation/build and gzip measurement. Docker smoke is repeated if delivery files change. Write `agent/orchestration/reports/6-review-fix.md` with exact results and fixes. No backend behaviour change, commit, KB or Phase 7.
