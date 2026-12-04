# Report 7-readme — complete project/demo running guide

**Status:** DONE for the documentation packet. This is not Phase 7-0 acceptance.

## What exists now

- `README.md` — complete full-stack entry point: architecture and exactly three business services; T1/T2/T3 call graph and hash correlation; searchable versus non-indexed attributes and secret policy; prerequisites/resources/ports; nested-repository revision workflow; `.env` and cold startup/dependency/job checks; guided real UI journey; generator defaults/scenarios/controls/finite run; real Keycloak API examples; verified live commands/evidence; development, diagnostics, troubleshooting, security, retention, and cleanup.
- `opentelemetry-demo/README.md` — three-module business guide with public/internal APIs, synthetic users, manual workflow, typed annotations, state/restart/configuration behavior, starter+parent installation, demo verification, and links to the root live procedures.
- `CLAUDE.md` — only the stale demo command block was changed: `./mvnw verify` replaces single-app `spring-boot:run`/Surefire-only instructions, and root Compose/live-wrapper commands were added. The standing autonomy instruction is unchanged.
- `agent/design-v2/03-low-level-design.md` already described the actual three-module architecture, so this packet made no design edit.

## Sources and evidence used

- Actual code/configuration: root `docker-compose.yml`, `.env.example`, deployment Dockerfiles/init scripts, `deploy/demo/load-generator/load_generator.py`, `deploy/demo/verify/{run-live.sh,live_smoke.py,verifier.py}`, all three demo application/controller/service classes, canonical query OpenAPI YAML, and both UI `package.json`/Playwright/Lighthouse configurations.
- `reports/7-infra.md`: 14-service Compose contract, four loopback publications, startup dependencies, least privilege, and resource/image contract.
- `reports/7-load.md`: exact generator defaults, bounds, 80/10/5/5 scenarios, retry/drain semantics, exit codes, and 16/16 result.
- `reports/7-propagation.md`: actual W3C correction and then-current 25/25 demo reactor result.
- `reports/7-live.md`: exact wrapper and inner commands, three cold PASS runs (471.238/482.933/477.666 seconds), all three evidence SHA-256 values, per-check L-08…L-12 outcomes, and cleanup limits.
- `reports/6-acceptance.md`: accepted 37 Vitest tests in 7 files, 6 Chromium tests, generation/typecheck/build, and Lighthouse 100/100/100 commands/results.
- The later `reports/7-live-review.md` and `briefs/7-review-fix.md` are explicitly reflected: the existing three runs are documented as development evidence, **not final acceptance of the corrected tree**. No newer review-fix report existed at handoff.

## Verification performed by this packet

- `python3 -B deploy/demo/verify/test_compose_contract.py` → **10/10 passed**.
- `python3 -B -m unittest discover -s deploy/demo/load-generator -v` → **16/16 passed**, including the bounded real loopback HTTP smoke.
- Documentation validator → both files' required text, relative link targets, and trailing-whitespace checks passed; all **20 root + 7 demo Bash blocks** passed `bash -n` without executing their commands.
- `PYTHONPATH="$PWD/deploy/demo/verify" python3 -B -c 'from verifier import keycloak_token; ...'` → manual API examples resolve the actual live-tested token function.
- `git diff --check` and `git -C opentelemetry-demo diff --check` → clean. Untracked README whitespace was covered by the documentation validator.

No full-stack run, Maven build, UI suite, or Lighthouse run was repeated. Those claims cite the execution reports above. Manual shell wrappers around the live-tested token/workflow functions are explicitly marked as not separately counted live checks.

## Deviations and limits

- Root `HEAD` is `e7bb4c0667904a676a7deaabd1ae422e55f077c8`; the nested demo still has an unborn `HEAD`. Therefore no committed compatible pair was invented. The root README documents the required nested-commit → full-demo-SHA recording → root-commit → both-SHA execution-report workflow and exact checkout assertion.
- Generator guided-journey instructions select only `scenario=success` plus `outcome=completed`, because correction/replay scenarios intentionally create additional traces.
- Cleanup distinguishes PostgreSQL's named volume from Kafka's container-local data; `down` removes Kafka with its container even without `-v`.

## Follow-ups for the orchestrator

- After the authorized review corrections and new final cold runs, refresh any changed test counts/evidence and record the actual committed root/demo SHA pair. Do not carry the three pre-correction runs forward as final acceptance.
- No KB, acceptance/state/plan checkbox, commit, or Phase 7-1…7-6 work was performed. Other agents' existing changes were left untouched.
