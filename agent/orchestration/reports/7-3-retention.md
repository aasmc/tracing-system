# Report 7-3-retention — real isolated Compose retention drill

**Status:** PASS after independent-review harness corrections — a new full real-time Compose run passed the strengthened boundary, exact-count, log-filter and cleanup assertions.

## Review history and corrections

The independent review returned **REJECT for assertion coverage, not for an observed retention failure**. The earlier live run in `/tmp/tcs-retention-drill-final-pass` was factually successful: old rows physically disappeared on schedule, the old operation disappeared from secured queries, fresh workflows remained visible, and its project cleanup completed. However, its harness did not explicitly enforce every claim.

After that review, `deploy/demo/retention/retention_drill.py` was strengthened as follows:

1. `expected_drop_epoch` is now enforced. A dedicated checkpoint proves the old rows still equal `13/34/6` at a recorded epoch strictly **before** the expected boundary. The first zero-row detection must have an epoch **greater than or equal to** `expected_drop_epoch`; an early zero detection fails instead of producing PASS.
2. The log rejection list now contains the general, case-insensitive **`no partition`** marker, which includes PostgreSQL's actual `no partition of relation` text, while retaining `23514`, `55P03`, and `lock timeout` checks.
3. A shared `EXPECTED_WORKFLOW_COUNTS = {spans: 13, attributes: 34, session_attributes: 6}` contract is applied to old and fresh workflows. Fresh-before counts must be exactly equal before and after the old drop, and fresh-after must exactly equal `13/34/6`; the former `min(...) > 0` checks are removed.

Only `deploy/demo/retention/` and this report were changed. Production failover, benchmark, Helm, application code, root Compose semantics, other agents' files and Phase 7-4…7-6 assets were not touched. No commit was created.

## Retention-specific implementation

- `deploy/demo/retention/docker-compose.retention.yml` overrides only the isolated drill: `window=5m`, `partition-width=1m`, `maintenance-interval=5s`, `partitions-ahead=2m`, `drop-grace=5s`, `drop-lock-timeout=1s`, `resource-refresh-interval=1m`, and `future-timestamp-tolerance=1m` (the production 5m default is invalid with 2m ahead coverage). Query, IdP and Keycloak host port lists are reset to empty to avoid collisions with other projects.
- `deploy/demo/retention/run-retention.sh` generates a unique project and runtime-only passwords, disables `.env` loading, and traps EXIT/INT/TERM to run `down -v --remove-orphans` only for that project. It records container/volume/network counts after cleanup.
- `deploy/demo/retention/retention_drill.py` executes real business workflows and secured Keycloak/API queries through the existing verifier, bounded startup/lag/drop polling, wall-clock sleeping, partition/metric/log evidence and the strengthened assertions above.

## New full live execution

```bash
deploy/demo/retention/run-retention.sh /tmp/tcs-retention-drill-review-fixed
```

- Compose project: `tcs-retention-1796363869-89125`
- New evidence directory: `/tmp/tcs-retention-drill-review-fixed/` (also reported as `/private/tmp/...`)
- Wrapper wall time / exit: **454.207 seconds / 0**
- Driver start/completion: **2026-12-04T05:57:50.183339Z → 2026-12-04T06:05:21.621306Z**
- `result.json` SHA-256: `88f66b89fe81d33ab8f1b69c9037068d630eb0ae82e47c977316889ebe84881d`
- `timeline.jsonl` SHA-256: `b7b5420185b3b3652292a6243277e0864c76a42ea3191f54ae9924a3b42fbef0`
- `final-compose.log` SHA-256: `35b7505d43d5f133598d5d0cc95a045bbb1ee21c2b672ba68edf6176c5f61042`

PostgreSQL, Kafka, Keycloak, ingester, query API and all three business services became healthy; `kafka-init`, `migrator` and `keycloak-init` exited 0. Startup containers had zero restarts/OOM kills. The migrator logged **“First partitions after migration: 16 created”** at `2026-12-04T05:58:01.700Z`.

No test clock or `MutableClock` was used. The host slept from **05:59:49.495265Z to 06:04:25.010095Z** (**275.514830 seconds**) and then bounded real-time polls continued through the expected drop. This is a new live drill, not a static-test result.

## Enforced expected boundary and old operation

The old workflow ran at **05:59:43.968793Z → 05:59:49.062319Z** and initially returned a complete secured `idp.login` operation:

- Session: `as-1e054507-7019-41fb-80ef-e5fea7898914`
- Traces: `35fc8142d8d2c969049eb51d2ce14521`, `b2346f6b66b9bd298daf42a4ce4fcb05`, `a4fc3e8fd7bd84882ac97b462498e80d`
- Kafka `received_at` range: **05:59:46.125Z → 05:59:47.646Z**
- Containing span partition: `span_p20261204t055900000000`, bounds **[05:59:00Z, 06:00:00Z)**; the matching trace-attribute partition had the same bounds.
- Expected drop: latest `upper_bound` + 5m window + 5s grace = **06:05:05.000Z** (`expected_drop_epoch=1796364305.0`).

The strengthened assertions produced two explicit boundary proofs:

- **Rows present before expected boundary:** at **06:04:29.304788Z** (`1796364269.3047879`), **35.695 seconds before** the expected boundary, old rows were exactly **13 spans / 34 attributes / 6 session attributes**. The harness would fail if this checkpoint were at/after the boundary or if any count differed.
- **No early PASS:** the first zero-row detection was **06:05:09.980065Z** (`1796364309.980065`), **4.980 seconds after** the expected boundary and **322.334 seconds after the last old record arrived**. All seven prior polls still contained 13/34/6. The harness explicitly requires `drop_detected_epoch >= expected_drop_epoch`.

After physical deletion, the old operation query at **06:05:10.601113Z** returned **HTTP 200 with no traces**.

## Exact before/after counts and fresh operations

Counts are restricted to each workflow's three trace IDs; session attributes additionally match its exact `idp.auth_session_id` value.

| Workflow / observation | Spans | Attributes | Session attributes | Secured query |
|---|---:|---:|---:|---|
| Old, initial | 13 | 34 | 6 | Complete 3-trace operation |
| Old, dedicated pre-boundary checkpoint | **13** | **34** | **6** | Before expected drop epoch |
| Old, first zero-row detection | **0** | **0** | **0** | HTTP 200, no traces afterward |
| Fresh-before, initial | 13 | 34 | 6 | Complete 3-trace operation |
| Fresh-before, after old drop | **13 = 13** | **34 = 34** | **6 = 6** | Still complete, 3 traces |
| Fresh-after, after old drop | **13** | **34** | **6** | Complete 3-trace operation |

The boundary-adjacent workflow ran at **06:04:25.011482Z → 06:04:29.073980Z**:

- Session: `as-91685ad0-cbca-4b36-98ea-fbdc76b2a3a8`
- Traces: `f9f4d643d391ffa9f21d33d4a335b504`, `3524150d714094fa04a5dad52a95e692`, `117721a928bb5d037601900a894e7153`
- Its before/after maps are exactly equal and each equals the shared 13/34/6 contract. Its post-drop secured wait returned `trace_count=3` at **06:05:11.390733Z**.

A second fresh workflow ran entirely after the old drop at **06:05:11.673465Z → 06:05:17.889923Z**:

- Session: `as-99d10456-91c8-49aa-a893-cbe2adc68593`
- Traces: `a36353146e69b27a6e6718c85a54c5d1`, `216a40794692ebf3b7b555e99a047fc1`, `8e148401d13a5b98bf85ad80519feacb`

Its counts exactly equal 13/34/6, proving acceptance and queryability after the boundary rather than merely nonzero persistence.

## Scheduled maintenance, lag and expanded error scan

- `data_partition` held **16 rows** at baseline and before the target drop. Ensure-ahead increased this to **18 rows** at **06:05:04.633533Z**; the next poll at **06:05:09.979763Z** returned it to **16 rows** after the scheduled drop. Final metadata contains eight current/future partitions per parent and neither old 05:59 partition.
- Both `tcs_partitions_dropped_total` series were **1.0** at baseline, **6.0** immediately before the target drop, and **7.0** at first old-row disappearance/finally, for `span` and `trace_attribute` alike.
- Final metrics recorded `tcs_partitions_ahead=158.0`, `tcs_ingest_records_total{outcome="accepted"}=237.0`, `expired=0.0`, and `dead_letter=0.0`.
- Kafka consumer lag was **0 at baseline**, **0 with the pre-boundary fresh workflow**, and **0 finally** at **06:05:19.641295Z**.
- The strengthened case-insensitive scan of the complete final Compose log found **no `23514`, `55P03`, `lock timeout`, or general `no partition`** text. Thus `no partition of relation` is covered by the live assertion as well as by this independent evidence scan; there were no no-partition insert failures or repeated drop-lock failures.
- Raw command outputs, all poll snapshots, metrics, workflow JSON, full logs and the machine-readable result remain in the new evidence directory.

## Cleanup verification

The EXIT trap ran project-scoped `down -v --remove-orphans`. `cleanup.txt` and independent post-run Docker label filters both confirm:

```text
project=tcs-retention-1796363869-89125
containers=0
volumes=0
networks=0
```

No other Compose/Testcontainers resource was stopped or removed. Local images and `/tmp` evidence remain. Shell/Python/Compose preflight checks are not presented as live proof; **this PASS comes from the new 454.207-second real Compose drill with the post-review assertions enabled**.
