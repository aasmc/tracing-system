# Report 7-review-fix — live verifier and evidence corrections

**Status:** DONE for the live/evidence-owner packet. Static, generator, Compose, and image checks are green. No final live smoke runs were started; the previous three runs remain development evidence only.

## Red reasons before implementation

- `cd deploy/demo/load-generator && python3 -B -m unittest test_load_generator.L06WorkflowTests.test_summary_fingerprints_cover_every_actual_generated_secret` failed with `KeyError: 'secret_fingerprints'`. The generator had no fingerprint summary, so generated wrong credentials, non-fixed OTPs, and raw codes/tokens were outside complete L-12 coverage.
- `cd deploy/demo/verify && python3 -B -m unittest test_live_evidence.SourceProvenanceTests test_live_evidence.SecretEvidenceTests` reported three errors: missing `repository_provenance`, `scan_tokenized_secrets`, and their required evidence behavior. This was the expected absent-implementation red state. A subsequent test-only correction added two missing `.encode()` calls in expected test hashes; the final checks below are clean.

## Raw-secret-free L-12 coverage

- `deploy/demo/load-generator/load_generator.py` now fingerprints every actual generated password, wrong password, OTP, wrong OTP, authorization code, and business access token at the point it is created/observed. A lock-protected set deduplicates SHA-256 values across workers. Only the final generator summary contains `secret_fingerprints` and `secret_fingerprint_count`; per-operation logs remain unchanged and contain neither raw secrets nor a raw-secret ledger. Fingerprints are also collected for failed/abandoned operations when the corresponding value was actually generated.
- `deploy/demo/verify/verifier.py` emits SHA-256 fingerprints for the known workflow password/OTP and every raw business authorization code/access token produced by its L-08, post-DLQ, and paused-L-11 flows. Raw values remain in process memory only.
- `deploy/demo/verify/live_smoke.py` validates the generator summary count and combines its fingerprints with verifier-flow and runtime-password fingerprints. Existing exact runtime-password/fixed-OTP log scans and key-name/hash SQL checks remain intact.
- New tokenized scanning covers Compose logs **and** the finite generator log. It hashes token-shaped candidates, including values embedded in JSON, `key=value`, quoted text, and punctuation boundaries, and compares only their SHA-256 values. Any match fails the run and records only the matched digest.
- A separate PostgreSQL query reads every textual value from span `attributes`, `events`, `links`, `scope_attributes`, `dropped_counts`, resource `attributes`, non-null span status/trace-state text, and every indexed `trace_attribute.value`. The host hashes every returned value without key-name filtering and compares all hashes against the complete fingerprint set. Raw query output is never written to evidence; only counts and matched hashes are recorded. Empty extraction or any raw-secret match fails the run.
- L-12 `run.json` now records generated fingerprint count, scanned log-token count, scanned textual-value count, unique textual-value hash count, and digest-only match lists alongside the pre-existing checks.

## Source provenance for every run

`live_smoke.py` captures `root` and nested `opentelemetry-demo` provenance at both start and finish and writes it to `source-provenance.json` and `run.json`.

- Each side records nullable `HEAD` (`null` for an unborn branch), deterministic `source_tree_sha256`, and source file count.
- The tree input is `git ls-files -z --cached --others --exclude-standard`: tracked files at their current working-tree content, staged/unstaged state, and untracked non-ignored files. Ignored files are excluded. Nested content is hashed independently because the root ignores that repository.
- Sorted relative path, executable/symlink/deleted marker, and SHA-256 content digest feed the aggregate tree hash. Missing tracked files therefore change the hash rather than disappearing silently.
- Finish recomputes both trees. `post_run_content_equivalent` requires both start/end tree hashes to match; a commit may move HEAD without invalidating equivalent content, while any content change fails an otherwise PASS run. Start/end HEADs remain available to distinguish that post-commit case.

Focused temporary-repository tests prove unborn HEAD handling, deterministic hashing, staged-plus-unstaged content, untracked inclusion, ignored exclusion, deletion detection, and content-based secret matching. No project commit was created.

## Verification evidence

```bash
python3 -B -m unittest discover -s deploy/demo/load-generator -v
```

Result: **17/17 tests OK**, including exact equality between the summary fingerprint set and SHA-256 hashes of every raw secret observed by the fake transport; serialized summaries contain none of those raw secrets.

```bash
python3 -B -m unittest discover -s deploy/demo/verify -v
```

Result: **13/13 tests OK** — existing Compose contract 10/10 plus three new secret/provenance tests.

```bash
bash -n deploy/demo/verify/run-live.sh deploy/keycloak/init-users.sh
python3 -B -c 'from pathlib import Path; files=[Path("deploy/demo/verify/verifier.py"),Path("deploy/demo/verify/live_smoke.py"),Path("deploy/demo/load-generator/load_generator.py")]; [compile(path.read_text(), str(path), "exec") for path in files]'
git diff --check
git -C opentelemetry-demo diff --check
```

Result: all exit 0.

With synthetic environment values and `COMPOSE_DISABLE_ENV_FILE=1`:

```bash
docker compose --profile verify config --quiet
docker compose --profile verify build verifier load-generator
```

Result: Compose config exit 0; both actual non-root images built successfully. Final image IDs were `tcs-demo-verifier:local` `sha256:df89bf392b6881959425aa8cf9eecc1341b349e265e36b26dcb15cc25ace14ee` and `tcs-load-generator:local` `sha256:8ae2e1896ecdbb232377136a1692a5ab77ad3b90b50fd994735dee4a5acc786c`. No Compose service was started.

## Files and boundaries

Changed: `deploy/demo/load-generator/load_generator.py`, `deploy/demo/load-generator/test_load_generator.py`, `deploy/demo/verify/verifier.py`, `deploy/demo/verify/live_smoke.py`, and new `deploy/demo/verify/test_live_evidence.py`. No Java business code/test, README, KB, or Phase 7-1…7-6 file was touched; no commit was made.

## Follow-up for the orchestrator

Run the final three cold live smokes only after the Java and README corrections are complete and explicitly dispatched. The new scans/provenance require that final live execution for acceptance; this packet intentionally does not claim it.
