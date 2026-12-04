# Brief 7-review-fix — Phase 7-0 independent review corrections

## Java owner (demo implementer)

- Fix the second-factor session workflow atomically across lookup, downstream OTP, code issuance and consumption. A per-session lock/monitor with a re-check is acceptable; do not serialize unrelated sessions globally. Barrier-controlled concurrent test: exactly one success/code, the other fails cleanly; invalid OTP still permits retry; no extra audit success event.
- Bind authorization-code redemption to stored issuing `clientId`. Mismatch is rejected without consuming the code or emitting a successful/misattributed audit event; correct client can redeem afterwards. Add full-context tests.
- Run full demo verify green. Do not edit root verifier/load/README.

## Live/evidence owner (live verifier)

- Strengthen L-12 to cover all deterministic generated passwords/wrong passwords/OTPs/wrong OTPs and every generated raw authorization/access code/token. A safe approach is SHA-256 secret fingerprints emitted only in the verifier's generator summary/evidence (never raw secrets), then exact/tokenized log scanning and hashing of all textual JSON/attribute values, not key-name filtering. Do not weaken existing scans or store raw secret ledgers.
- Record root+nested `HEAD` (nullable if unborn) and deterministic source-tree hashes covering tracked, staged/unstaged and untracked non-ignored source files for every run. Include provenance in run.json/evidence summary and verify post-commit source content equivalence.
- Run static/generator/Compose checks after fixes. Do not run final three live smoke runs until Java and README corrections are complete and the orchestrator dispatches that packet.
- Write `reports/7-review-fix.md` with red reasons, scan coverage and provenance mechanism. No commit/KB/Phase 7-1…7-6.

The previous three live runs are development evidence only, not final acceptance for the corrected tree.
