# Report 7-live-final — reviewed Phase 7-0 live evidence

**Status:** DONE — three consecutive cold runs under the corrected verifier passed L-08…L-12, complete secret scans, and root+nested source-provenance gates. This is execution evidence, not review self-approval.

## Exact execution

Read-only preflight before the sequence:

```bash
python3 -B -m unittest discover -s deploy/demo/load-generator
python3 -B -m unittest discover -s deploy/demo/verify
bash -n deploy/demo/verify/run-live.sh
git diff --check
git -C opentelemetry-demo diff --check
```

Results: generator **17/17 OK**, verifier/evidence including Compose contract **13/13 OK**, shell and diff checks exit 0.

Final sequence, chained so any failure would stop subsequent runs:

```bash
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-reviewed/run1 && \
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-reviewed/run2 && \
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-reviewed/run3
```

Overall exit: **0**. Total wrapper wall time: **1472.903 seconds**. No source file was edited during the sequence. Every run cold-executed `down -v --remove-orphans`, rebuilt all images, started the real Compose stack, and used the existing cleanup traps. Evidence is outside both git repositories at `/tmp/tcs-live-phase7-reviewed/run{1,2,3}/`.

## Per-run results and hashes

The evidence digest was independently recomputed after completion from every file except `run.json`, using the recorded path/content-hash algorithm; all three recomputations matched. `run_json_sha256` is the SHA-256 of the complete machine-readable result.

| Run | Checks | Elapsed seconds | Evidence SHA-256 | `run.json` SHA-256 |
|---|---|---:|---|---|
| 1 | PASS, L-08…L-12 | 488.462 | `edf6dd3b36b447ea3ddd6a1edd6f2e460aa39922003121c6b7bfe6657746285b` | `d575531f0a9e329ead7dfd2e5f814504af061765f1ea8a476e1c3b154866c687` |
| 2 | PASS, L-08…L-12 | 488.743 | `2123d4978e530a314f73df72bc58f301abf73410358a9df9bd0e0ba2aca3665f` | `5649aee70a26dc4107418b74c7de468be7534027a17f7dde262338f50b8a988b` |
| 3 | PASS, L-08…L-12 | 486.788 | `caaab2595747c9dce1c885bbe5bbb55e1af935008a35b09b531153ae89f3e4e2` | `149d55befdf26136fbac5c6fb559e58f5c686825e3c071833a23d83c3aec700e` |

Every run recorded healthy `postgres`, `kafka`, `ingester`, `query-api`, `keycloak`, `idp-service`, `account-service`, `audit-service`, `tc-ui`, and initial `load-generator`; `kafka-init`, `migrator`, and `keycloak-init` exited 0. Image/container/startup evidence is in each `images.json` and `startup.json`.

## Root and nested source provenance

Every run contains `source-provenance.json` and the same structure in `run.json`, with start/end snapshots. Start and end content was equivalent in every run, and the final trees were identical across all three runs.

| Run | Root HEAD | Root tree SHA-256 | Root files | Nested HEAD | Nested tree SHA-256 | Nested files | Start=end content |
|---|---|---|---:|---|---|---:|---|
| 1 | `e7bb4c0667904a676a7deaabd1ae422e55f077c8` | `88f627b428a1f1b657cb96701da1aa1355fc624fa4ba916d18ab1915793cc494` | 677 | `null` (unborn) | `d7ad754a12987d0b86240818ef6caa9728b7916934f3f96bf5e8adbad4f6da12` | 68 | `true` |
| 2 | `e7bb4c0667904a676a7deaabd1ae422e55f077c8` | `88f627b428a1f1b657cb96701da1aa1355fc624fa4ba916d18ab1915793cc494` | 677 | `null` (unborn) | `d7ad754a12987d0b86240818ef6caa9728b7916934f3f96bf5e8adbad4f6da12` | 68 | `true` |
| 3 | `e7bb4c0667904a676a7deaabd1ae422e55f077c8` | `88f627b428a1f1b657cb96701da1aa1355fc624fa4ba916d18ab1915793cc494` | 677 | `null` (unborn) | `d7ad754a12987d0b86240818ef6caa9728b7916934f3f96bf5e8adbad4f6da12` | 68 | `true` |

The hashes cover current content of tracked files, staged and unstaged changes, and untracked non-ignored files, including executable/symlink/deleted markers. This binds all three results to the corrected source content, not merely to image IDs or HEAD alone.

## L-08…L-12 evidence

- **L-08:** Each known complete business workflow returned exactly three complete traces in first-factor/second-factor/token order, with expected service sets, IdP roots, timeline, session and SHA-256 authorization-code links, searchable session values, and non-indexed `otp.attempt`. Real Keycloak tokens had the public issuer, `tcs-api` audience, and demo `tcs.read` scope. Run 1/2/3 trace IDs respectively were `266be363…/ad814218…/7d6630d…`, `da3c207a…/12ff7280…/057dba0c…`, and `800f9671…/1c44ebc0…/07ea79d0…`; full values are in each `run.json` and `l08.json`.
- **L-09:** All three pinned Playwright 1.55.0 headless Chromium journeys passed with zero retries and zero browser/JS errors. Each performed real Keycloak demo login, attribute search, three operation bars, T1/T2/T3 navigation, and the deep-linked drawer with `otp.attempt` visible but absent from indexed keys. Missing/invalid API tokens returned 401; noaccess returned 403. JSON logs and two screenshots are saved per run.
- **L-10:** Each unique invalid protobuf record reached real `otlp-traces.dlq` with exact original key/value, `UNDECODABLE`, and source partition/offset headers. `dead_letter` increased 0→1, then another full three-trace workflow succeeded. Producer/consumer output and metric evidence are in `12-l10-*`.
- **L-11:** Host PostgreSQL pause produced total consumer lag **5 / 11 / 1** in runs 1/2/3. Two bounded operation checks while paused returned no data; trace-bearing data would fail. Python `finally` and the shell trap unpaused PostgreSQL. Recovery returned exactly three complete traces, with **13 span rows = 13 distinct logical identities** in each run and every Kafka current offset equal to log-end offset (lag 0). See `13-l11-*`.
- **L-12:** Positive CORS returned 200 with the UI origin; negative returned 403 without an allow-origin header. All finite loads started/completed **300/300** operations with zero failures. Durations were **304.532 / 305.909 / 303.679 seconds**; maximum sampled lag was **18 / 33 / 29** and final lag was 0. All nine remaining long-running services were healthy, with zero restarts and no OOM. This is finite business-load smoke evidence, not a profile-M benchmark.

## Complete raw-secret-free scans

The generator/verifier emitted **753 unique generated-secret SHA-256 fingerprints per run**, covering all actual deterministic correct/wrong passwords and OTPs plus every generated raw business authorization code/access token, including the explicit verifier and paused-outage flows. No raw-secret ledger was written.

| Run | Generated fingerprints | Log tokens hashed | Textual JSON/attribute values hashed | Unique textual hashes | Raw-secret matches |
|---|---:|---:|---:|---:|---|
| 1 | 753 | 4,004 | 51,304 | 718 | 0 |
| 2 | 753 | 3,958 | 51,322 | 718 | 0 |
| 3 | 753 | 4,010 | 51,304 | 718 | 0 |

Scanning included Compose logs and the finite generator log, exact runtime-password/fixed-OTP checks, and tokenized matching for generated values embedded in JSON, key-value, quoted, or punctuation-delimited text. PostgreSQL extraction hashed all textual values from span/resource JSON, events, links, scope attributes, dropped counts, status/trace-state text, and indexed attribute values without key-name filtering. Raw SQL output was not persisted. Existing secret-key and authorization-code-hash checks also remained active: zero secret-attribute rows and zero malformed code hashes in every run.

## Failures, cleanup, and boundaries

- There were **no failures in this final chained sequence**. Earlier development runs are not represented as final reviewed acceptance.
- Post-sequence Docker filters returned **0 containers, 0 volumes, and 0 networks** for `tcs-phase7-live`. Only those Compose resources were removed; local images and `/tmp` evidence remain.
- No README, KB, Java business/test, commit, or Phase 7-1…7-6 work was produced by this execution. No independent review or self-approval is claimed.
