# Phase 6 UI re-review (agent-20, 2026-12-03)

**Verdict:** CHANGES REQUIRED — one residual virtualization issue.

- **MEDIUM:** manual wheel/trackpad scrolling can remove the remembered focused row from the rendered slice. Every remaining treeitem then has `tabIndex=-1`, and the non-focusable tree cannot be re-entered by Tab. Ensure a visible fallback row receives `tabIndex=0`; add manual-scroll → focus elsewhere → Tab re-entry coverage in unit and Chromium tests.

The other five findings are confirmed resolved: retained-user renewal recovery, late deep links/keyboard commands (apart from this residual), measured placeholder contrast, actual-page Lighthouse readiness/URL/content, and MSW cursor/title fidelity plus unique simultaneous errors. No additional regression or Phase 7 work found. Review was read-only.
