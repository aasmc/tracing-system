# Brief 7-load — Phase 7-0 business load generator, L-06 red first

## Scope

Own only `deploy/demo/load-generator/*.py` (implementation/tests); do not edit its Dockerfile/Compose entry, demo Java, UI, KB or README in this packet.

1. Write **L-06 unittest tests red first** with a deterministic fake HTTP transport: complete three-request workflows, scenario selection/mix, unique synthetic users/sessions, bounded workers/in-flight requests, per-request timeout, bounded exponential retries for network/5xx only, no blind business-4xx retries, ambiguous single-use step abandonment, jittered think time, graceful SIGTERM and finite duration. Prove it generates business operations, not isolated endpoint spam.
2. Implement stdlib-only `load_generator.py`: default 1 operation/s, 2 workers, 50 users; 80 % complete success, 10 % invalid-OTP bounded retry/completion-or-abandon, 5 % bad-password followed by corrected new login, 5 % expired/invalid second-factor/token workflow. Environment controls `LOAD_RATE`, `LOAD_WORKERS`, `LOAD_USERS`, `LOAD_DURATION`, `LOAD_SEED`, base URL and request timeouts.
3. The generator sends no traceparent on top-level calls. It never logs passwords/OTPs/raw codes/tokens. Structured counters/logs may emit successful session ids and scenario/latency/error counts for UI copying. Handle SIGTERM cleanly and report finite-run totals/nonzero failure policy clearly.
4. Validate all configuration bounds and fail fast with useful messages. No third-party packages, threads without joins, fixed-sleep correctness assertions or unbounded queues.

## Verification/report

- Record exact L-06 red reasons before implementation, then run `python3 -m unittest` (or conventional stdlib discovery) green, plus a bounded finite smoke against a fake/local server without opening external ports.
- Write root `agent/orchestration/reports/7-load.md` with API/env contract, test counts and live Compose dependencies. Return verbatim. No commit/KB/README/Phase 7-1…7-6.
