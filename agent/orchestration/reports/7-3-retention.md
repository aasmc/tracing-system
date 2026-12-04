# Report 7-3-retention — real isolated Compose retention drill

**Status:** PASS — the real scheduled-maintenance drill completed with a 5-minute retention window, 1-minute partition width, production UTC wall clock, before/after database and secured-query proof, and project-scoped cleanup.

## Implementation

Created only the retention-specific assets and this report:

- `deploy/demo/retention/docker-compose.retention.yml` — a small override for `window=5m`, `partition-width=1m`, `maintenance-interval=5s`, `partitions-ahead=2m`, `drop-grace=5s`, `drop-lock-timeout=1s`, `resource-refresh-interval=1m`, and drill-required `future-timestamp-tolerance=1m` (the production default of 5m is invalid with 2m ahead coverage). Query, IdP and Keycloak host port lists are reset to empty to avoid collisions with other projects.
- `deploy/demo/retention/run-retention.sh` — generates a unique Compose project name and runtime-only passwords, disables `.env` loading, and traps EXIT/INT/TERM to run `down -v --remove-orphans` only for that project. It records container/volume/network counts after cleanup.
- `deploy/demo/retention/retention_drill.py` — bounded startup/workflow/query/lag/drop polling, real-time sleep, partition/metric/log evidence and assertions. It uses the existing verifier image for actual three-step business workflows and Keycloak-secured API calls.

The root `docker-compose.yml`, production retention defaults, application code, other agents' files, README/KB and Phase 7-4…7-6 assets were not changed. No commit was created.

## Final live execution

```bash
deploy/demo/retention/run-retention.sh /tmp/tcs-retention-drill-final-pass
```

- Compose project: `tcs-retention-1796359211-50005`
- Evidence: `/tmp/tcs-retention-drill-final-pass/` (also reported by Docker/macOS as `/private/tmp/...`)
- Wrapper wall time: **489.179 seconds**
- Driver start/completion: **2026-12-04T04:40:12.048950Z → 2026-12-04T04:48:18.565830Z**
- `result.json` SHA-256: `55bc09c9ab235b663985fe22df6d736e83a79f9594e6fe40be872dfbbf099faf`
- `timeline.jsonl` SHA-256: `c7fd6e743b681a02da0159f99396fa053d057193273907e4592abbabae5c14cf`
- `final-compose.log` SHA-256: `f3aedcd0d0aa25d64feb54330fb44904b4efeda3ecfbdd72a6c027a130c4a345`

PostgreSQL, Kafka, Keycloak, ingester, query API and all three business services became healthy; `kafka-init`, `migrator` and `keycloak-init` exited 0. Startup containers had zero restarts/OOM kills. The migrator logged **“First partitions after migration: 16 created”** at `2026-12-04T04:40:21.539Z`.

No test clock or `MutableClock` was used. The drill slept on the host from **04:42:03.655958Z to 04:47:40.001543Z** (**336.345585 seconds**) and then used bounded real-time polls through the scheduled drop. Earlier setup-only attempts were discarded and cleaned; none is used as retention evidence.

## Exact old-operation boundary and timings

The old workflow ran at **04:41:56.990663Z → 04:42:03.178274Z** and was initially returned as a complete secured `idp.login` operation with three traces:

- Session: `as-c1e3848e-10fd-4525-815f-d47a1b4419b1`
- Traces: `1aa0f8bf0d507107cd6e1a4e753622cb`, `4e77d99583df493cc0f973311ae35f0a`, `d7bbb36db9b117dfcbca87a6ddb70bf2`
- Kafka `received_at` range in PostgreSQL: **04:42:00.709Z → 04:42:02.157Z**
- Containing span partition: `span_p20261204t044200000000`, bounds **[04:42:00Z, 04:43:00Z)**; the matching trace-attribute partition had the same time bounds.
- Computed earliest scheduled drop: latest partition `upper_bound` + 5m window + 5s grace = **04:48:05.000Z**.
- Bounded polls observed both old parent tables empty at **04:48:07.697652Z**, 2.698 seconds after the computed boundary and **365.541 seconds after the last old record was received**. The five-second scheduler/poll interval accounts for the detection delay.

The old operation query executed after physical deletion at **04:48:08.281530Z** returned **HTTP 200 with no traces**. Thus expiry was proven both in storage and through the real secured API, not inferred from a static test.

## Before/after rows and fresh-workflow queries

Counts below are restricted to each workflow's three trace IDs; `session attributes` additionally counts its exact `idp.auth_session_id` value.

| Workflow / observation | Span rows | Trace-attribute rows | Session attributes | Secured operation result |
|---|---:|---:|---:|---|
| Old, before expiry | 13 | 34 | 6 | Complete 3-trace operation |
| Old, after scheduled drop | **0** | **0** | **0** | **HTTP 200, no traces** |
| Fresh-before, initially visible | 13 | 34 | 6 | Complete 3-trace operation |
| Fresh-before, after old drop | **13** | **34** | **6** | **Still complete, 3 traces** |
| Fresh-after, after old drop | **13** | **34** | **6** | **Complete 3-trace operation** |

The boundary-adjacent workflow ran at **04:47:40.002821Z → 04:47:44.179363Z**, immediately before the old partition's expected drop:

- Session: `as-bd1eb13b-8b31-484e-b5f7-38bce645cb6d`
- Traces: `8ab5fb519f739f54e8db89a4440ffd19`, `f41c895585535f7713e539240bc9ddac`, `ade0d65a9b225c60a60b1d8ec64b4405`
- It was still fully queryable after old-row deletion; the post-drop wait completed at **04:48:08.969222Z** with `trace_count=3`.

A second fresh workflow then ran entirely after the old drop at **04:48:09.196840Z → 04:48:14.207664Z**:

- Session: `as-81de0694-825d-4c8d-90e6-5d2217f0260f`
- Traces: `a6a8c2656bfd5bb925193de26b06aee8`, `0297863494b2d79a5a16f83570d61d85`, `88b356fb708b3cbccbab78777e6468a6`

Its complete operation and all 13/34/6 rows prove that new records arriving after the boundary were accepted and remained queryable.

## Scheduled ensure/drop, lag and error evidence

- `data_partition` snapshots captured every drop poll. The table held **16 rows** at baseline and before the old drop. At **04:48:02.313438Z**, ensure-ahead coverage had increased it to **18 rows**; at **04:48:07.697194Z**, the scheduled drop returned it to **16 rows**. Final metadata contains eight current/future partitions for each parent and neither old 04:42 partition.
- `tcs_partitions_dropped_total{table="span"}` and `{table="trace_attribute"}` were both **1.0** at baseline, **7.0** immediately before the target drop, and **8.0** when old rows disappeared/finally. This proves actual committed drops across both parents, not only query-side time filtering.
- Final maintenance metrics also recorded `tcs_partitions_ahead=161.0`, `tcs_ingest_records_total{outcome="accepted"}=258.0`, `expired=0.0`, and `dead_letter=0.0`.
- Kafka consumer lag for `tc-ingester`/`otlp-traces` was **0 at baseline**, **0 with the pre-boundary fresh workflow**, and **0 finally** (`04:48:16.626929Z`).
- A case-insensitive scan of the complete final Compose log found **no `23514`, `55P03`, `lock timeout`, or `no partition for`**. Therefore there were no no-partition insert failures and no repeated drop-lock failures. The live assertions also reject any of those markers in the ingester log.
- Raw command outputs, per-poll partition JSON, Prometheus selections, workflow JSON, full Compose logs and the machine-readable result are retained in the evidence directory.

## Cleanup verification

The EXIT trap ran project-scoped `down -v --remove-orphans`. `cleanup.txt` and independent post-run Docker label filters both confirm:

```text
project=tcs-retention-1796359211-50005
containers=0
volumes=0
networks=0
```

No other Compose/Testcontainers resource was stopped or removed. Local images and `/tmp` evidence remain. Shell syntax, Python parsing and Compose config validation were used only as preflight checks; **the PASS above comes from the real 489.179-second Compose drill, not from static tests**.
