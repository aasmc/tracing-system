# Report 7-load — Phase 7-0 business load generator, L-06

**Status:** DONE

## What exists now

- `deploy/demo/load-generator/load_generator.py`: stdlib-only CLI and reusable workflow/runner classes. It drives business operations through IdP `POST /demo/login/first-factor`, `/second-factor` and `/token`, using client `bookstore-web` and the demo's `user-000`…`user-049` credential/OTP catalog. Successful operations always execute the complete first-factor → second-factor → token chain; they are not independent endpoint requests.
- Scenario selection is deterministic from `LOAD_SEED` plus operation id: 80% complete success; 10% wrong OTP followed by one corrected second-factor attempt (attempts 1 and 2), then completion or abandonment; 5% bad password followed by a corrected new login; 5% complete login followed by an expected single-use authorization-code rejection on token replay. Synthetic users are assigned by operation id and server-issued sessions are never shared between operations.
- First-factor network errors and HTTP 5xx receive at most three total attempts with deterministic 50 ms/100 ms exponential backoff. Business 4xx responses are not blindly retried. Second-factor and token network/5xx outcomes are treated as ambiguous single-use steps and abandoned without replay. Every HTTP call receives the configured timeout; top-level requests do not add `traceparent`.
- `LoadGenerator` uses a queue bounded to worker count, bounds peak in-flight work by workers, schedules at the configured operation rate, supports jittered 10–50 ms think time, stops scheduling on finite duration/SIGTERM/SIGINT, drains accepted work and joins every worker. JSON lines contain operation/scenario/outcome/request totals, safe error categories and successful session ids only; passwords, OTPs, raw authorization codes and access tokens are not logged.
- `deploy/demo/load-generator/test_load_generator.py`: 16 deterministic L-06 `unittest` tests with fake queued/stateful HTTP transports, barrier-based concurrency checks without sleep-based assertions, signal/configuration/log-safety checks and a bounded real-HTTP loopback smoke.

## API and environment contract

- `LOAD_RATE`: operations per second, default `1.0`; finite, `0 < value <= 10000`.
- `LOAD_WORKERS`: worker and in-flight bound, default `2`; integer `1…128`.
- `LOAD_USERS`: synthetic catalog size, default `50`; integer `1…50`.
- `LOAD_DURATION`: optional finite run duration in seconds, default unset (run until signal); finite and greater than zero when set.
- `LOAD_SEED`: deterministic integer seed, default `0`.
- `LOAD_BASE_URL`: absolute IdP HTTP(S) base URL without query/fragment, default `http://localhost:8082`; a trailing slash is normalized away.
- `LOAD_REQUEST_TIMEOUT`: per-request timeout in seconds, default `1.0`; finite, `0 < value <= 120`.
- Configuration errors print a structured message to stderr and exit `2`. A completed/signalled run exits `1` if any operation failed or was unexpectedly/ambiguously abandoned, otherwise `0`; the intentional invalid-token rejection is an expected outcome, not a failure. Final JSON summary includes started/finished/completed/failed operations, requests, peak in-flight count, scenario mix and outcome counts.

## Verification

- Red first, before implementation: `python3 -m unittest discover -s deploy/demo/load-generator -v` → **FAILED**, 1 discovery error (`test_load_generator`), exact reason `ModuleNotFoundError: No module named 'load_generator'` at `test_load_generator.py:13`; no implementation module existed.
- Final full run: `python3 -m unittest discover -s deploy/demo/load-generator -v` → **OK, 16/16 tests passed** in 0.901 s. Coverage includes workflow request order/topology, exact scenario thresholds and seeded mix, 50 unique users/sessions, OTP/password/token branches, timeout propagation, no top-level `traceparent`, bounded exponential network/5xx retries, no blind 4xx retry, ambiguous single-use abandonment, secret-free JSON logs, bounded workers/queue/in-flight work, joined threads, SIGTERM and finite duration.
- Separate bounded smoke: `cd deploy/demo/load-generator && python3 -m unittest test_load_generator.L06LoopbackSmokeTests -v` → **OK, 1/1 passed**. It ran the real `UrllibTransport` and finite two-worker generator against `ThreadingHTTPServer` bound to `127.0.0.1` on an ephemeral port, then shut down and joined the server; no external port or service was used.

## Deviations from the brief / design

- None. No Dockerfile, Compose, Java demo, UI, KB, README or Phase 7-1…7-6 file was changed; no commit was created.

## Follow-ups for the orchestrator

- No live Compose stack was started or verified in this packet. Live acceptance still needs the Compose-provided load-generator image/environment and reachable `idp-service` (with its account/audit dependencies), followed by real Kafka export → TCS ingestion/query and UI copy/correlation checks. The generator itself has no direct Kafka, database, TCS or UI dependency; those remain full-stack observation dependencies rather than unit/smoke prerequisites.
