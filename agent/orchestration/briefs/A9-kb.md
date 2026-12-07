# Brief A9-kb — knowledge base for analytics and important traces

Update only `docs/knowledge-base/index.html` and `agent/orchestration/reports/A9-kb.md` after accepted A1–A9. Base commit `77ec5d1`. Mandatory project skill `tcs-knowledge-base` applies; invoke/read it and follow all requirements.

Required content from actual code, not plan aspirations:
- Domain widget/rule/criteria/retention validation and operation fingerprint.
- Schema 003/004: settings, important storage, operation projection and versioned work requests, PK/FK/cascade/index/grants rationale.
- Ingest revision snapshot/double-read, AND/OR classification, full-trace stats, same-transaction copy, late spans, afterCommit/versioned backfill and expiry cleanup; scheduler pool/advisory lock separation.
- Query settings CRUD/revision/optimistic locking, ordinary/important REPEATABLE READ routing, analytics CTE counts/groups/windows, operation projector pending CAS/merge/live rebuild and important operations.
- UI analytics/settings/important pages, admin/read scopes, URL windows, auto refresh, errors/expiry/partial/authoritative importance.
- Demo settings initialization and real analytics/retention verification, without presenting excluded production scope as done.

Preserve unrelated sections where possible. Add/update autonomous inline SVG/JS animations for real write/read/projection/analytics/retention paths; auto-run/repeat only while visible, pause on hidden page and provide understandable reduced-motion state. Modern restrained design, no external dependencies, file:// support, Russian text and no plan-section references. Update footer date and commit to `77ec5d1` (or current HEAD at completion).

Verify in real Chromium desktop and mobile: no JS errors/horizontal overflow, anchors, autoplay+repeat, pause/resume if present and reduced-motion. Check actual DOM/animation state rather than only screenshots. Remove generated browser outputs that are not deliverables. Report checks/evidence in `agent/orchestration/reports/A9-kb.md`. Do not commit or edit other files.
