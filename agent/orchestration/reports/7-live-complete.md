# Report 7-live-complete — residual background-secret evidence closed

**Status:** DONE — three consecutive cold runs passed with the stopped initial background load-generator included in every L-12 fingerprint union, log scan, and PostgreSQL textual-value scan. This is execution evidence, not review self-approval.

## Residual correction and focused regression

`deploy/demo/verify/live_smoke.py` now stops the initial background generator, captures its real Compose log, and requires exactly one clean generator summary. Validation checks operation counts, zero failures, fingerprint count/list uniqueness, and 64-lowercase-hex digest shape. The digest-only summary is saved as `04-background-summary.json` and in `run.json` under `initial_background_load`.

Before either secret scan, `merge_generated_secret_fingerprints` computes and records four lists: `initial_background`, `finite_load`, `verifier_flows`, and their `union`. Omitting the initial background therefore changes both the recorded source counts and the actual scan input; no assertion was weakened.

Focused red-first regression:

```bash
cd deploy/demo/verify
python3 -B -m unittest test_live_evidence.SecretEvidenceTests.test_initial_background_fingerprints_are_required_in_union
```

Before implementation it failed with `AttributeError: module 'live_smoke' has no attribute 'merge_generated_secret_fingerprints'`. After implementation it passes, using disjoint background-only, finite-only, verifier-only, and shared digests to prove that the background-only digest cannot be omitted from the union.

Final non-live checks: generator **17/17 OK**, verifier/evidence including Compose **14/14 OK**, shell and both `git diff --check` commands exit 0.

## Exact final sequence

No source file was edited during the runs. The commands were chained so a failure would stop the sequence:

```bash
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-complete/run1 && \
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-complete/run2 && \
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-complete/run3
```

Overall exit: **0**. Total wrapper wall time: **1471.217 seconds**. Every run cold-executed `down -v --remove-orphans`, rebuilt all images, started the real stack, captured the stopped initial generator, completed L-08…L-12, and used the cleanup traps. Evidence is at `/tmp/tcs-live-phase7-complete/run{1,2,3}/` outside both git repositories.

## Exact per-run fingerprint unions

The counts below were independently reconstructed after completion from `04-background-summary.json`, the finite summary in `14-l12-load.log`, and the three verifier-flow JSON outputs. Each reconstruction matched `run.json` exactly.

| Run | Background operations / failures | Background fingerprints | Finite-load fingerprints | Verifier-flow fingerprints | Final union scanned |
|---|---|---:|---:|---:|---:|
| 1 | 8 / 0 | 32 | 745 | 8 | **769** |
| 2 | 9 / 0 | 36 | 745 | 8 | **771** |
| 3 | 8 / 0 | 32 | 745 | 8 | **769** |

The previous incomplete union was 753 (745 finite + 8 verifier). The corrected scans add 16 unique background code/token fingerprints in runs 1 and 3 and 18 in run 2. Deterministic background credentials already covered by finite load are deduplicated; the ninth background operation in run 2 contributes two additional unique random code/token fingerprints.

## Per-run evidence hashes and scan results

Evidence hashes were independently recomputed from all files except `run.json` using the recorded path/content-hash algorithm. `run_json_sha256` hashes the complete machine result.

| Run | Result / elapsed | Evidence SHA-256 | `run.json` SHA-256 |
|---|---|---|---|
| 1 | PASS / 483.355 s | `8f38624406c3b3b067afffbc3f4471d8a078808756a852b7b26ab620544c91db` | `e9136142db1a460bcc6875a1a289287d9bf8b4296b6b8c06bdf44bb60f61e983` |
| 2 | PASS / 482.608 s | `c0b2e40ebe2cea7d7cfa84e3566c6744238dad95c38500d64c0d90784c0ded0f` | `67ead030ac88f98e19603e34754778330415898acb9020bf1deed2461d87e814` |
| 3 | PASS / 495.741 s | `7de9ef6558afc11b68f4df0237de70cb04c34f7d49bb9ec6294109550981a357` | `2db80d4cb502bff6381ba5ffb6c50cd5d28375d4f99ad374df2eecdde906fffc` |

| Run | Log tokens hashed | PostgreSQL textual values hashed | Unique textual hashes | Log matches | PostgreSQL matches |
|---|---:|---:|---:|---:|---:|
| 1 | 4,012 | 51,310 | 718 | 0 | 0 |
| 2 | 3,944 | 51,461 | 720 | 0 | 0 |
| 3 | 3,968 | 51,340 | 718 | 0 | 0 |

All exact runtime-password/fixed-OTP scans, tokenized generated-secret scans, all-textual-JSON/attribute hashing, existing secret-key checks, and authorization-code-hash checks remained active. Every run also had zero secret-attribute rows and zero malformed code hashes. No raw-secret ledger or raw SQL value output was persisted.

## Root and nested source provenance

Each run recorded identical start/end trees in `source-provenance.json` and `run.json`, and the same trees across all three runs.

| Run | Root HEAD / files | Root tree SHA-256 | Nested HEAD / files | Nested tree SHA-256 | Start=end |
|---|---|---|---|---|---|
| 1 | `e7bb4c0667904a676a7deaabd1ae422e55f077c8` / 679 | `1c71cccd3f3b3f534f679c88c6858504641df99b10ed2d22c38d2a35f52baf92` | `null` (unborn) / 68 | `d7ad754a12987d0b86240818ef6caa9728b7916934f3f96bf5e8adbad4f6da12` | `true` |
| 2 | `e7bb4c0667904a676a7deaabd1ae422e55f077c8` / 679 | `1c71cccd3f3b3f534f679c88c6858504641df99b10ed2d22c38d2a35f52baf92` | `null` (unborn) / 68 | `d7ad754a12987d0b86240818ef6caa9728b7916934f3f96bf5e8adbad4f6da12` | `true` |
| 3 | `e7bb4c0667904a676a7deaabd1ae422e55f077c8` / 679 | `1c71cccd3f3b3f534f679c88c6858504641df99b10ed2d22c38d2a35f52baf92` | `null` (unborn) / 68 | `d7ad754a12987d0b86240818ef6caa9728b7916934f3f96bf5e8adbad4f6da12` | `true` |

The source hashes cover tracked working-tree content, staged/unstaged changes, untracked non-ignored files, and executable/symlink/deleted markers. No source drift occurred.

## L-08…L-12 and startup evidence

- Every run rebuilt all images and recorded healthy `postgres`, `kafka`, `ingester`, `query-api`, `keycloak`, `idp-service`, `account-service`, `audit-service`, `tc-ui`, and initial `load-generator`; `kafka-init`, `migrator`, and `keycloak-init` exited 0. See `images.json` and `startup.json`.
- **L-08:** Exactly three complete traces per known workflow, with expected services, roots, timeline, session and SHA-256 code links, searchable session attributes, and non-indexed `otp.attempt`. Real Keycloak issuer/audience/scope checks passed.
- **L-09:** Three zero-retry real Chromium journeys passed with no browser/JS errors, real Keycloak login, three operation bars, all traces, deep-linked drawer, and correct indexed-key exclusion. Missing/invalid tokens were 401; noaccess was 403.
- **L-10:** Each poison record preserved exact key/value and UNDECODABLE/source headers in the real DLQ; `dead_letter` increased 0→1 and a subsequent complete workflow passed.
- **L-11:** Paused lag was **11 / 1 / 11** in runs 1/2/3. Recovery returned exactly three traces and **13 span rows = 13 distinct identities**, with final lag 0 and no offset loss. Python `finally` and shell traps unpaused PostgreSQL.
- **L-12:** All loads started/completed **300/300** operations with zero failures. Durations were **301.844 / 307.525 / 306.084 seconds**, maximum sampled lag **0 / 16 / 28**, and final lag 0. All nine remaining long-running services were healthy with zero restarts and no OOM. CORS positive/negative and all secret checks passed. This is finite smoke, not a profile-M benchmark.

## Cleanup and boundaries

- There were **no failures in this final sequence**. Earlier runs remain development evidence and are not needed to establish these corrected results.
- Post-sequence Docker filters returned **0 containers, 0 volumes, and 0 networks** for `tcs-phase7-live`; only those resources were removed. Local images and `/tmp` evidence remain.
- No README, KB, Java business/test, commit, or Phase 7-1…7-6 work was produced. No independent review or self-approval is claimed.
